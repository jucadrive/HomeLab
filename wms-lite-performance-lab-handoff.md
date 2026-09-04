# WMS-lite Inventory Allocation Performance Lab

## 1. 프로젝트 목적

이 프로젝트의 목적은 **재고 할당(Inventory Allocation)에서 발생하는 동시성 문제를 직접 재현하고, 여러 동시성 제어 전략과 DB 최적화 기법을 동일한 부하 조건에서 비교하여 최종 설계를 선택하는 것**이다.

단순히 기능을 구현하는 것이 아니라 아래 흐름을 직접 검증하는 것이 핵심이다.

1. Naive 구현으로 동시성 오류 재현
2. Optimistic / Pessimistic / Atomic 방식 비교
3. 정합성과 성능을 동시에 평가
4. 선택된 방식 위에서 DB 최적화
5. Redis / Kafka / Resilience까지 확장
6. 실험 전후 수치를 남겨 포트폴리오로 활용

핵심 질문은 다음과 같다.

- 동시 요청에서 재고 초과 할당을 어떻게 막을 것인가?
- 정합성을 보장하면서 처리량과 latency를 얼마나 개선할 수 있는가?
- 애플리케이션 수준 락, DB 락, Atomic SQL 중 어떤 방식이 HOT SKU 경쟁 상황에 가장 적합한가?
- 이후 Redis / Kafka 등을 적용하면 DB 병목을 얼마나 줄일 수 있는가?

---

## 2. 기본 아키텍처

아키텍처는 **Pragmatic DDD + Modular Monolith**로 유지한다.

```text
com.example.wms
├── product
├── warehouse
├── inventory
├── order
└── allocation
```

핵심 도메인:

- Product
- Warehouse
- Inventory
- OutboundOrder
- InventoryAllocation

V0/V1 범위:

- 주문당 상품 1개
- 단일 warehouse
- location / picking / shipping / lot / expiry 제외
- Inventory는 `onHandQuantity`, `reservedQuantity` 보유

중요 제약조건:

```sql
CONSTRAINT uk_inventory_product_warehouse UNIQUE(product_id, warehouse_id),
CHECK(on_hand_quantity >= 0),
CHECK(reserved_quantity >= 0),
CHECK(reserved_quantity <= on_hand_quantity)
```

핵심 비즈니스 불변식:

```text
reserved_quantity == SUM(active RESERVED allocation quantities)
SUM(active RESERVED allocation quantities) <= on_hand_quantity
```

---

## 3. 공통 부하 테스트 조건

V1 주요 비교는 아래 조건을 동일하게 사용했다.

```text
100 VUs
1000 shared iterations
HOT SKU 1개
initial on_hand_quantity = 100
initial reserved_quantity = 0
quantity = 1
매 요청마다 unique orderNo / requestId
```

각 반복 테스트 전 DB reset 수행:

```sql
DELETE FROM inventory_allocation;
DELETE FROM outbound_order;

UPDATE inventory
SET reserved_quantity = 0
WHERE product_id = (
    SELECT id
    FROM product
    WHERE sku = 'SKU-HOT-001'
);
```

각 전략별로 Spring Boot 프로세스는 한 번 실행한 상태에서 5회 연속 테스트했고, 매 테스트 사이 DB는 초기화했다.

첫 번째 run은 JVM/JIT/Hibernate/connection pool/DB cache warm-up 영향이 크게 나타났기 때문에, 최종 비교에서는 다음 두 기준을 함께 사용했다.

- 5회 중앙값
- warm run 2~5 평균

---

# 4. V0 - Naive Read-Modify-Write

## 구현 방식

```text
SELECT Inventory
→ Java에서 available 계산
→ inventory.reserve(quantity)
→ JPA dirty checking UPDATE
```

동시성 제어 없음.

## 결과

```text
총 요청: 1000
HTTP 200: 840
Fail: 160
Inventory reserved_quantity: 100
InventoryAllocation COUNT: 840
InventoryAllocation SUM(quantity): 840
```

정상 기대값:

```text
Success = 100
OutOfStock = 900
Allocation SUM = 100
reserved = 100
```

실제 결과:

```text
840건 business success
physical stock = 100
Over-allocation = 740
```

핵심 원인:

**Lost Update**

여러 transaction이 같은 `reserved_quantity = N`을 읽고 동시에 `N + 1`로 갱신하면서 서로의 UPDATE를 덮어썼다.

중요한 표현:

> “740 allocations were lost”가 아니라, Inventory의 reserved update가 Lost Update로 덮어써졌고, 그 결과 실제 재고 100개임에도 840건의 Allocation이 성공하여 740건의 Over-allocation이 발생했다.

V0는 성능 수치가 좋아 보이지만 비즈니스적으로 틀린 구현이다.

---

# 5. V1 - Optimistic Lock

## 5.1 Optimistic Lock - No Retry

### 구현

Inventory에 version 추가.

```java
@Version
@Column(nullable = false)
private Long version;
```

Flyway:

```sql
ALTER TABLE inventory
ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
```

Hibernate versioned update 개념:

```sql
UPDATE inventory
SET reserved_quantity = 21,
    version = 8
WHERE id = 1
  AND version = 7;
```

stale transaction은 affected rows = 0이 되어 optimistic lock exception 발생.

### 1회 테스트 결과

```text
Success = 100
Optimistic conflict = 774
OutOfStock = 126
Over-allocation = 0
reserved = 100
Allocation SUM = 100
```

성능:

```text
RPS ≈ 711
Avg ≈ 138ms
p95 ≈ 849ms
```

결론:

- Lost Update 방지 성공
- 정합성 확보
- HOT row에서 conflict가 매우 많음
- business failure 대부분이 실제 OOS가 아니라 concurrency conflict

---

## 5.2 Optimistic Lock + Retry

### 구현 개념

Retry orchestration과 transaction attempt를 별도 bean으로 분리.

```text
AllocationRetryService       ← retry orchestration, NO @Transactional
        ↓
AllocationService.allocate() ← one attempt, @Transactional
        ↓
DB read → reserve → commit
```

retry는 반드시 새로운 transaction + fresh persistence context + fresh DB read에서 수행한다.

3 attempts 사용.

```java
for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
    try {
        return allocationService.allocate(command);
    } catch (OptimisticLockingFailureException e) {
        if (attempt == MAX_ATTEMPTS) {
            throw new OptimisticRetryExhaustedException(...);
        }
    }
}
```

### 5회 반복 결과

| Run | Success | Retry Exhausted | OOS | RPS | Avg | Median | p90 | p95 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| 1 | 100 | 202 | 698 | 707.82 | 138.82ms | 32.38ms | 417.91ms | 902.51ms |
| 2 | 100 | 223 | 677 | 2060.68 | 44.15ms | 25.34ms | 100.46ms | 122.37ms |
| 3 | 100 | 226 | 674 | 2243.19 | 42.56ms | 26.39ms | 93.73ms | 112.76ms |
| 4 | 100 | 214 | 686 | 2237.88 | 41.54ms | 25.42ms | 90.12ms | 110.44ms |
| 5 | 100 | 215 | 685 | 2256.65 | 42.24ms | 22.20ms | 93.48ms | 113.33ms |

5회 중앙값:

```text
RPS = 2237.88 req/s
Avg = 42.56ms
Median = 25.42ms
p90 = 93.73ms
p95 = 113.33ms
```

Warm run 2~5 평균:

```text
RPS ≈ 2199.60 req/s
Avg ≈ 42.62ms
p95 ≈ 114.73ms
```

Warm business outcome 평균:

```text
Success = 100
Retry Exhausted ≈ 219.5
OutOfStock ≈ 680.5
```

특징:

- 정합성 유지
- Over-allocation 0
- warm 상태 성능 매우 안정적
- 세 전략 중 p95 가장 우수
- 다만 약 20%대 요청이 최종 business state가 아니라 retry exhausted로 종료

---

# 6. V1 - Pessimistic Lock

## 구현

```java
@Lock(LockModeType.PESSIMISTIC_WRITE)
@Query("""
    select i
    from Inventory i
    where i.product.id = :productId
      and i.warehouse.id = :warehouseId
""")
Optional<Inventory> findByProductIdAndWarehouseIdForUpdate(...);
```

개념적으로 PostgreSQL의 `SELECT ... FOR UPDATE`.

row write lock을 transaction commit/rollback까지 유지.

## 5회 반복 결과

| Run | Success | OOS | RPS | Avg | Median | p90 | p95 |
|---|---:|---:|---:|---:|---:|---:|---:|
| 1 | 100 | 900 | 612.48 | 159.35ms | 81.83ms | 454.15ms | 691.32ms |
| 2 | 100 | 900 | 1166.09 | 81.69ms | 65.42ms | 161.30ms | 200.80ms |
| 3 | 100 | 900 | 1312.86 | 72.03ms | 64.27ms | 123.46ms | 147.30ms |
| 4 | 100 | 900 | 1332.60 | 70.86ms | 63.54ms | 121.27ms | 143.40ms |
| 5 | 100 | 900 | 889.15 | 107.98ms | 66.44ms | 247.22ms | 347.18ms |

5회 중앙값:

```text
RPS = 1166.09 req/s
Avg = 81.69ms
Median = 65.42ms
p90 = 161.30ms
p95 = 200.80ms
```

Warm run 2~5 평균:

```text
RPS ≈ 1175.17 req/s
Avg ≈ 83.14ms
p95 ≈ 209.67ms
```

Warm run 2~5 중앙값:

```text
RPS ≈ 1239.47 req/s
Avg ≈ 76.86ms
p95 ≈ 174.05ms
```

특징:

- 항상 정확히 100 success + 900 OOS
- concurrency terminal failure 없음
- business outcome이 가장 단순함
- HOT row에서 transaction이 줄을 서므로 throughput 낮음
- DB connection을 점유한 채 waiting 가능
- tail latency 및 run 간 변동성 큼

---

# 7. V1 - Atomic Conditional Update

## 구현

```java
@Modifying
@Query("""
    update Inventory i
       set i.reservedQuantity = i.reservedQuantity + :quantity
     where i.product.id = :productId
       and i.warehouse.id = :warehouseId
       and i.reservedQuantity + :quantity <= i.onHandQuantity
""")
int reserveAtomically(...);
```

핵심:

```text
affected rows = 1 → reservation success
affected rows = 0 → OutOfStock
```

검증과 변경을 하나의 SQL statement에 결합해 Read-Modify-Write race를 제거.

주의:

Atomic UPDATE도 DB 내부 row-level concurrency control/lock을 사용한다. “락이 없다”가 아니다.

## Early Update vs Late Update 실험

Atomic UPDATE를 transaction 후반으로 옮겨 lock 보유 시간을 줄이는 실험을 했지만 오히려 성능이 악화됐다.

이유:

```text
1000 요청 중 900개가 실패(OOS)
```

Late Update에서는 실패할 900건도 Product/Warehouse/Inventory 조회, 객체 생성, persist/flush 준비 등을 수행한 후 마지막에 실패하므로 불필요한 작업과 rollback 비용이 증가했다.

따라서 **Early Atomic Update**를 최종 유지.

## 5회 반복 결과

| Run | Success | OOS | RPS | Avg | Median | p90 | p95 |
|---|---:|---:|---:|---:|---:|---:|---:|
| 1 | 100 | 900 | 701.56 | 140.76ms | 20.31ms | 615.11ms | 913.73ms |
| 2 | 100 | 900 | 1863.21 | 51.77ms | 7.66ms | 226.90ms | 326.25ms |
| 3 | 100 | 900 | 2798.63 | 33.04ms | 6.36ms | 138.02ms | 207.66ms |
| 4 | 100 | 900 | 2420.09 | 38.84ms | 6.51ms | 162.60ms | 225.47ms |
| 5 | 100 | 900 | 3157.81 | 29.21ms | 6.72ms | 123.04ms | 169.13ms |

5회 중앙값:

```text
RPS = 2420.09 req/s
Avg = 38.84ms
Median ≈ 6.72ms
p90 = 162.60ms
p95 = 225.47ms
```

Warm run 2~5 평균:

```text
RPS ≈ 2559.93 req/s
Avg ≈ 38.22ms
Median ≈ 6.81ms
p90 ≈ 162.64ms
p95 ≈ 232.13ms
```

특징:

- 항상 정확히 100 success + 900 OOS
- concurrency terminal failure 없음
- Over-allocation 0
- warm throughput 가장 높음
- median latency 압도적으로 낮음
- 일부 실제 경쟁 요청에서 tail latency 존재

---

# 8. V1 최종 비교

| 전략 | 정합성 | Business outcome | 5회 Median RPS | Warm RPS 평균 | 5회 Median Avg | Warm Avg | 5회 Median p95 | Warm p95 평균 |
|---|---|---|---:|---:|---:|---:|---:|---:|
| Optimistic + Retry | O | 100 Success / ~220 Retry Exhausted / ~680 OOS | 2237.88 | 2199.60 | 42.56ms | 42.62ms | **113.33ms** | **114.73ms** |
| Pessimistic | O | 100 Success / 900 OOS | 1166.09 | 1175.17 | 81.69ms | 83.14ms | 200.80ms | 209.67ms |
| **Atomic Update** | **O** | **100 Success / 900 OOS** | **2420.09** | **2559.93** | **38.84ms** | **38.22ms** | 225.47ms | 232.13ms |

## 최종 순위

```text
1위: Atomic Update
2위: Optimistic + Retry
3위: Pessimistic Lock
```

## Atomic 선택 이유

재고 할당 도메인에서 우선순위:

1. Over-allocation 방지
2. 실제 business state를 정확하게 반환
3. 높은 처리량
4. 낮은 latency
5. 구현 복잡도

Atomic은:

```text
100 Success
900 OutOfStock
0 concurrency failure
0 Over-allocation
```

을 유지하면서 warm 평균 약 **2,560 req/s**로 가장 높은 throughput을 기록했다.

Optimistic + Retry는 p95가 가장 좋고 warm 성능도 안정적이지만, 약 20% 이상의 요청이 `OptimisticRetryExhausted`로 끝난다.

Pessimistic Lock은 결과는 단순하지만 HOT row serialization 비용이 가장 크다.

## 포트폴리오용 결론 문구

> 초기 구현에서는 재고를 조회한 후 애플리케이션에서 수량을 계산하고 갱신하는 Read-Modify-Write 구조를 사용했으며, 100개의 재고에 1,000건의 동시 요청을 발생시킨 결과 840건이 성공하여 740건의 초과 할당이 발생했다.
>
> 이를 해결하기 위해 Optimistic Lock, Pessimistic Lock, Atomic Conditional Update 세 전략을 구현하여 각각 동일한 100 VU / 1,000 요청 환경에서 DB를 초기화하며 5회 반복 측정했다.
>
> Optimistic Lock + Retry는 warm 상태에서 약 2,200 req/s와 약 115ms의 p95로 우수한 성능을 보였지만 약 20% 이상의 요청에서 retry exhaustion이 발생했다. Pessimistic Lock은 정확히 100건의 성공과 900건의 OutOfStock을 보장했지만 약 1,175 req/s로 가장 낮은 처리량을 기록했다.
>
> Atomic Conditional Update는 정확히 100건의 성공과 900건의 OutOfStock을 유지하면서 warm 상태 평균 약 2,560 req/s로 가장 높은 처리량을 보였으며, 별도의 concurrency failure 없이 재고 정합성을 유지했다. 이에 따라 재고 할당 로직의 최종 동시성 제어 방식으로 Atomic Conditional Update를 선택했다.
>
> 다만 Atomic Update는 median latency가 약 7ms로 매우 낮은 반면 p95는 약 232ms로 일부 HOT-row 경쟁 요청에서 tail latency가 발생하는 특성을 확인했으며, 이후 단계에서는 DB 및 트랜잭션 최적화를 통해 이를 개선한다.

---

# 9. Git / 브랜치 전략

현재 main은 V0 Naive baseline을 그대로 보존한다.

```text
main (V0 naive baseline)
│
├─ experiment/v1-optimistic
├─ experiment/v1-pessimistic
└─ experiment/v1-atomic
       │
       └─ experiment/v2-db-optimized
              │
              └─ experiment/v3-redis
                     │
                     └─ experiment/v4-kafka-outbox
```

현재 상태:

- `v0-naive` tag 존재
- `v1-optimistic-no-retry` tag 존재
- `v1-optimistic-retry` tag 존재
- `v1-pessimistic` tag 존재
- `v1-atomic` tag 존재
- `v2-db-optimized` tag 존재
- `v3-redis` tag 존재
- `experiment/v4-kafka-outbox`에서 V4 구현 및 측정 완료

main은 V0 재현용 baseline으로 유지한다.

V2 이후는 `experiment/v1-atomic`에서 분기한 계보로 이어간다.

---

# 10. V2 - DB Optimization

## 목적

**V1에서 선택한 Atomic Update 방식은 유지하고, DB 접근 비용 / SQL 수 / transaction 범위 / connection 사용량을 최적화한다.**

동시성 알고리즘 자체를 바꾸지 않는다.

## 핵심 실험 항목

### 10.1 현재 SQL 관측

먼저 Allocation 요청 1건당 실제 SQL 개수와 순서를 확인한다.

일시적으로:

```yaml
logging:
  level:
    org.hibernate.SQL: DEBUG
```

확인 대상 예시:

```text
SELECT product
SELECT warehouse
SELECT inventory
UPDATE inventory atomic
INSERT outbound_order
INSERT inventory_allocation
```

목표:

- 요청 1건당 DB round trip 수 파악
- 불필요한 SELECT 여부 확인
- flush 순서 확인
- Atomic UPDATE 위치 확인

부하테스트 시 SQL DEBUG 로그는 OFF.

### 10.2 EXPLAIN ANALYZE

Inventory 조회:

```sql
EXPLAIN ANALYZE
SELECT *
FROM inventory
WHERE product_id = 4
  AND warehouse_id = 1;
```

Atomic update:

```sql
EXPLAIN ANALYZE
UPDATE inventory
SET reserved_quantity = reserved_quantity + 1
WHERE product_id = 4
  AND warehouse_id = 1
  AND reserved_quantity + 1 <= on_hand_quantity;
```

확인:

- Seq Scan / Index Scan
- actual time
- rows
- loops
- index condition

이미 존재하는 `UNIQUE(product_id, warehouse_id)`가 실제로 index로 활용되는지 확인.

### 10.3 불필요한 SELECT 제거

검토 항목:

- Product 전체 entity 조회가 정말 필요한가?
- Warehouse 전체 entity 조회가 필요한가?
- Inventory entity를 stock 판단용으로 다시 읽고 있지 않은가?
- `getReferenceById()`로 association만 연결할 수 있는가?
- inventory ID lightweight query가 더 나은가?

주의:

재고 수량 판단은 반드시 Atomic UPDATE의 affected row count가 기준.

### 10.4 JPQL vs Native SQL 비교

현재 JPQL bulk update와 native SQL을 동일 조건에서 비교.

예:

```sql
UPDATE inventory
SET reserved_quantity = reserved_quantity + :quantity
WHERE product_id = :productId
  AND warehouse_id = :warehouseId
  AND reserved_quantity + :quantity <= on_hand_quantity;
```

측정:

- RPS
- avg
- median
- p95
- DB CPU
- query count

### 10.5 Transaction 범위 축소

확인:

- Atomic update 이후 불필요하게 긴 작업이 있는가?
- 외부 I/O가 transaction 안에 들어가 있지 않은가?
- commit까지 lock을 오래 유지하는 구간은 어디인가?

단, Early Atomic이 Late Atomic보다 좋았던 이유를 기억해야 한다.

실패 요청 90%를 조기에 종료하는 fast-fail 특성을 유지한다.

### 10.6 HikariCP Connection Pool

검토:

- maximumPoolSize
- minimumIdle
- connectionTimeout

테스트 예:

```text
pool = 10
pool = 20
pool = 30
```

주의:

connection pool을 늘린다고 무조건 성능이 좋아지는 것은 아니다.
HOT row lock에서는 오히려 waiting transaction을 더 늘릴 수 있다.

### 10.7 V2 종료 조건

V1 Atomic baseline 대비:

- 정합성 동일
- success = 100
- OOS = 900
- over-allocation = 0
- RPS 개선 또는 DB round trip 감소
- p95 개선 여부 확인

가능하면 동일 조건 5회 반복.

최종 tag 예:

```text
v2-db-optimized
```

---

# 11. V3 - Redis

## 목적

DB HOT row 경쟁을 줄이고, read/write 부하 일부를 Redis로 분산하는 실험.

Atomic DB 방식은 baseline/fallback으로 유지한다.

## 후보 실험

### 11.1 Redis 재고 카운터

```text
Redis DECR / Lua Script
```

재고 차감/예약을 Redis에서 먼저 수행하고 DB 반영.

Lua script 예시 개념:

```text
if stock >= quantity
    stock = stock - quantity
    return success
else
    return out_of_stock
end
```

Redis 단일 명령/Lua script로 atomicity 확보.

### 11.2 Cache Aside

- product / warehouse 정적성 높은 정보 cache
- Inventory read cache 여부 검토

주의:

재고는 strong consistency가 중요하므로 단순 cache-aside만으로 authoritative stock을 관리하지 않는다.

### 11.3 Redis 적용 시 반드시 볼 문제

- Redis 장애 시 fallback
- DB와 Redis mismatch
- process crash 후 복구
- double reservation
- 재처리
- TTL 사용 여부
- Redis persistence 정책

### 11.4 측정

V2와 동일 workload + 더 높은 VU도 추가.

예:

```text
100 VUs / 1000 requests
300 VUs / 3000 requests
500 VUs / 5000 requests
```

측정:

- RPS
- p95
- DB CPU
- Redis ops/sec
- DB query count

최종 tag:

```text
v3-redis
```

---

# 12. V4 - Kafka / Event-Driven Processing

## 목적

재고 할당 이후의 후속 처리를 비동기화하여 request transaction을 짧게 만들고 확장성을 높인다.

Atomic stock reservation 자체를 무조건 Kafka로 넘기는 것이 목적이 아니다.

## 추천 구조

```text
Client
  ↓
Allocation API
  ↓
Atomic Inventory Reservation
  ↓
DB commit
  ↓
AllocationReserved Event
  ↓
Kafka
  ↓
Consumers
  ├─ Picking preparation
  ├─ Notification
  ├─ Audit
  └─ Analytics
```

핵심 학습 항목:

- producer / consumer
- partition key
- ordering
- consumer group
- at-least-once delivery
- duplicate event
- retry / DLQ

### Outbox Pattern 검토

DB commit과 Kafka publish 사이의 dual-write 문제를 해결하기 위해 Outbox Pattern 적용 후보.

```text
Transaction
├─ inventory update
├─ allocation insert
└─ outbox_event insert

commit
↓
outbox publisher
↓
Kafka
```

측정:

- API latency
- event publish latency
- consumer lag
- throughput
- DB write 증가량

최종 tag:

```text
v4-kafka
```

---

# 13. V5 - Resilience / Idempotency / Recovery

## 목적

단순 성능 실험을 넘어, 실제 운영에서 발생하는 재시도 / 장애 / 중복 / 부분 실패를 견디는 구조로 확장.

## 핵심 항목

### 13.1 Idempotency

현재 requestId를 활용하여 duplicate request 방지.

예:

```text
UNIQUE(request_id)
```

같은 request가 재전송되어도 allocation이 중복 생성되지 않아야 함.

검증:

```text
동일 requestId 100회 전송
→ 실제 allocation 1건
```

### 13.2 Retry Policy

- retry 대상 exception 구분
- max attempts
- exponential backoff
- jitter
- retry storm 방지

### 13.3 Timeout

- DB lock timeout
- HTTP timeout
- Redis timeout
- Kafka producer timeout

### 13.4 Circuit Breaker

Redis/Kafka/외부 시스템 장애 시 적용 후보.

Resilience4j 등 검토 가능.

### 13.5 DLQ

Kafka consumer 반복 실패 이벤트를 DLQ로 이동.

### 13.6 Recovery / Reconciliation

재고 정합성 검증 job.

```sql
SELECT
    inventory.reserved_quantity,
    SUM(inventory_allocation.quantity)
```

불일치 탐지.

자동 보정 여부는 별도 정책으로 분리.

### 13.7 장애 실험

예:

- allocation commit 직후 app kill
- Redis down
- Kafka down
- consumer crash
- DB restart
- duplicate request
- timeout 후 client retry

목표:

```text
중복 allocation 없음
재고 불변식 유지
이벤트 재처리 가능
복구 가능
```

최종 tag:

```text
v5-resilience
```

---

# 14. 전체 로드맵

```text
V0 Naive
│
│  Lost Update / Over-allocation 재현
│
├─ V1 Optimistic
│     ├─ No Retry
│     └─ Retry
│
├─ V1 Pessimistic
│
└─ V1 Atomic  ← 최종 선택
       │
       ▼
V2 DB Optimization
       │
       ▼
V3 Redis
       │
       ▼
V4 Kafka / Event Driven
       │
       ▼
V5 Resilience / Idempotency / Recovery
```

---

# 15. 현재 상태와 다음 단계

현재 checkout branch:

```text
experiment/v4-kafka-outbox
```

완료한 단계:

1. V2: DB round trip 감소 및 Atomic Update 유지
2. V3: Redis Lua로 품절 요청 DB offload
3. V4: Transactional Outbox와 Kafka 발행/소비, Kafka 장애 복구 검증

V5 Resilience / Idempotency / Recovery 핵심 검증을 완료했다.

완료 항목:

1. 동일 `requestId` 재전송 시 allocation이 한 번만 생성되는 API 멱등성
2. Outbox/Kafka 중복 발행을 Consumer가 안전하게 skip하는 Consumer 멱등성
3. Publisher exponential backoff, DB `DEAD` 격리, 수동 replay
4. Redis와 DB 장부 가용 재고의 불일치 탐지 및 수동 복구 검증

Consumer-side Kafka DLQ는 실제 Consumer가 아직 로그 외의 후속 업무를 수행하지 않으므로 보류했다. 실제 알림·피킹·외부 연동 작업을 추가한 뒤 Consumer 실패 retry/DLQ를 확장한다.

---

# 16. 실험 전체에서 유지해야 할 규칙

- 정합성이 깨진 성능 개선은 실패
- 매 테스트 전 DB 상태 확인
- 동일 workload 유지
- 첫 run cold-start 영향 구분
- 가능한 한 5회 반복
- 평균만 보지 말고 median / p95 함께 기록
- throughput만 보지 말고 business outcome 확인
- DB row lock / transaction duration / connection pool을 함께 본다
- 모든 실험은 branch / tag로 상태 보존
- 포트폴리오에서는 “무엇을 적용했다”보다 “왜 바꿨고, 무엇을 측정했고, 어떤 trade-off를 발견했는가”를 설명한다

---

# 17. V2 - DB Optimization 결과

## 17.1 SQL 관측과 실행 계획

V1 Atomic 성공 경로를 SQL DEBUG로 관측한 결과, Atomic UPDATE 이후 Product, Warehouse, Inventory 전체 entity 조회와 주문 상태 변경에 따른 추가 UPDATE가 발생했다.

```text
UPDATE inventory (atomic reservation)
SELECT product
SELECT warehouse
SELECT inventory
INSERT outbound_order
INSERT inventory_allocation
UPDATE outbound_order
COMMIT
```

`EXPLAIN (ANALYZE, BUFFERS)` 결과 inventory table은 4행뿐이라 `Seq Scan`이 선택됐다.

```text
Rows Removed by Filter: 3
actual scan time: 0.009ms
Buffers: shared hit=1
```

이는 작은 table에서 한 페이지를 읽어 4행을 검사하는 비용이 index 접근보다 낮기 때문이다. `(product_id, warehouse_id)`에는 기존 `UNIQUE` 제약조건으로 생성된 복합 unique index가 존재하므로, 동일 index를 추가하지 않았다. 이 HOT SKU 부하에서 주요 병목은 index lookup이 아니라 같은 inventory row의 경쟁과 commit까지의 transaction 작업량이다.

## 17.2 적용한 변경

Atomic Conditional Update와 early fast-fail은 유지했다. 재고 수량 판단은 계속 Atomic UPDATE의 affected row count가 기준이다.

1. Product와 Warehouse는 `getReferenceById()`로 association만 연결해 entity SELECT를 제거했다.
2. Inventory는 전체 entity 대신 ID만 조회하고 `getReferenceById(inventoryId)`로 InventoryAllocation의 FK를 연결했다.
3. `order.allocate()`를 `outboundOrderRepository.save(order)` 전에 호출해 `ALLOCATED` 상태를 최초 INSERT에 포함하고 dirty-checking UPDATE를 제거했다.

변경 후 성공 경로는 아래 DB 작업을 목표로 한다.

```text
UPDATE inventory (atomic reservation)
SELECT inventory.id
INSERT outbound_order
INSERT inventory_allocation
COMMIT
```

OOS 요청은 Atomic UPDATE 직후 종료하므로, 재고가 모두 소진된 뒤 발생하는 900개 요청의 불필요한 조회·객체 생성·rollback 준비를 피한다.

## 17.3 동일 조건 k6 결과

조건은 V1 Atomic baseline과 동일하다.

```text
100 VUs
1000 shared iterations
HOT SKU 1개
initial on_hand_quantity = 100
initial reserved_quantity = 0
quantity = 1
```

매 run 전 `inventory_allocation`, `outbound_order`를 삭제하고 대상 inventory의 `reserved_quantity`를 0으로 초기화했다.

| Run | Success | OOS | Unexpected Error | RPS | Avg | Median | p90 | p95 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| 1 | 100 | 900 | 0 | 2173.83 | 43.08ms | 7.50ms | 182.55ms | 264.78ms |
| 2 | 100 | 900 | 0 | 3380.82 | 26.79ms | 8.49ms | 101.03ms | 149.28ms |
| 3 | 100 | 900 | 0 | 2678.85 | 34.40ms | 6.55ms | 145.98ms | 192.38ms |
| 4 | 100 | 900 | 0 | 3624.73 | 24.01ms | 8.00ms | 87.12ms | 121.03ms |
| 5 | 100 | 900 | 0 | 3784.49 | 23.35ms | 8.25ms | 87.02ms | 120.65ms |

모든 run에서 다음 정합성 조건을 만족했다.

```text
Success = 100
OutOfStock = 900
Over-allocation = 0
Unexpected Error = 0
```

## 17.4 V1 Atomic baseline 대비

| 지표 | V1 Atomic 5회 중앙값 | V2 5회 중앙값 | 변화 |
|---|---:|---:|---:|
| RPS | 2420.09 | 3380.82 | **+39.7%** |
| Avg | 38.84ms | 26.79ms | **-31.0%** |
| Median | 6.72ms | 8.00ms | +19.0% |
| p95 | 225.47ms | 149.28ms | **-33.8%** |

V2 전체 5회 평균은 다음과 같다.

```text
RPS = 3128.54 req/s
Avg = 30.33ms
Median = 7.76ms
p90 = 120.74ms
p95 = 169.63ms
```

run 1은 다른 run보다 낮은 RPS와 높은 p95를 기록했지만 임의로 제외하지 않고 5회 중앙값에 반영했다. run 2~5 평균은 RPS 3367.22 req/s, Avg 27.14ms, p95 145.84ms이다.

## 17.5 V2 결론

Product/Warehouse/Inventory의 불필요한 entity 조회와 주문 상태 UPDATE를 줄여, inventory row lock을 획득한 뒤 commit까지의 DB 작업량을 축소했다. 그 결과 정합성을 유지하면서 V1 Atomic baseline 대비 5회 중앙 RPS는 39.7% 증가했고 p95는 33.8% 감소했다.

Median latency는 소폭 상승했지만, V2의 종료 조건인 정합성 유지, DB round trip 감소, RPS 개선, p95 개선을 모두 만족했다. 따라서 V2는 `v2-db-optimized` 태그로 보존할 수 있는 완료 상태다.

---

# 18. V3 - Redis Lua 재고 게이트 결과

## 18.1 목적과 설계

V2의 Atomic Conditional Update는 정합성을 보장하지만, 재고가 소진된 뒤에도 모든 요청이 DB의 HOT inventory row까지 도달한다. V3의 목표는 **품절 요청을 Redis에서 먼저 차단해 DB HOT row 경쟁을 줄이는 것**이다.

Redis와 Kafka는 역할이 다르다. Redis는 할당 요청의 동기 경로에 있고, Kafka는 할당 이후 이벤트의 비동기 경로에 있다.

```text
Client
  ↓
Redis Lua: 가용 재고 확인 및 감소
  ├─ 재고 부족 → 즉시 OutOfStock 응답 (DB 미접근)
  └─ 예약 가능 → DB Atomic Conditional Update
                    ↓
               주문/할당 저장
```

Lua script는 Redis 카운터의 가용 수량 확인과 감소를 하나의 atomic operation으로 수행한다. Redis에서 성공한 요청도 DB Atomic Update와 주문/할당 저장을 수행한다. 즉 Redis가 DB의 재고 정합성 처리 전체를 대체한 것은 아니며, 특히 2,900건의 품절 요청을 DB에 보내지 않는 fast-fail 게이트 역할을 한다.

## 18.2 테스트 조건

V2의 100 VU / 1,000 요청 결과와 별도로, Redis의 DB offload 효과를 확인하기 위해 더 높은 동일 비율의 workload를 사용했다.

```text
300 VUs
3000 shared iterations
HOT SKU 1개
initial stock = 100
quantity = 1
예상: Success 100 / OutOfStock 2900
```

매 run 전 PostgreSQL의 주문·할당·예약 수량과 Redis 재고 키를 초기화했다. V3와 이후 V4 비교는 모두 이 조건으로 수행했다.

## 18.3 5회 반복 결과

| Run | Success | OOS | Unexpected Error | RPS | Avg | Median | p90 | p95 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| 1 | 100 | 2900 | 0 | 5775.66 | 33.46ms | 19.98ms | 38.00ms | 43.99ms |
| 2 | 100 | 2900 | 0 | 7454.87 | 30.71ms | 21.99ms | 36.69ms | 48.26ms |
| 3 | 100 | 2900 | 0 | 7322.55 | 29.39ms | 20.91ms | 31.99ms | 39.40ms |
| 4 | 100 | 2900 | 0 | 9865.88 | 27.00ms | 23.71ms | 32.80ms | 38.97ms |
| 5 | 100 | 2900 | 0 | 10589.35 | 25.91ms | 21.31ms | 33.63ms | 42.79ms |

5회 중앙값:

```text
RPS = 7454.87 req/s
Avg = 29.39ms
Median = 21.31ms
p90 = 33.63ms
p95 = 42.79ms
```

## 18.4 V2 대비 해석

V2의 300 VU / 3,000 요청 기준 중앙값(RPS 5155.94, Avg 53.32ms, Median 27.87ms, p90 155.92ms, p95 262.18ms)과 비교하면 V3는 다음 변화를 보였다.

| 지표 | V2 DB Optimized | V3 Redis Lua | 변화 |
|---|---:|---:|---:|
| RPS | 5155.94 | 7454.87 | **+44.6%** |
| Avg | 53.32ms | 29.39ms | **-44.9%** |
| Median | 27.87ms | 21.31ms | **-23.5%** |
| p90 | 155.92ms | 33.63ms | **-78.4%** |
| p95 | 262.18ms | 42.79ms | **-83.7%** |

2,900건의 품절 요청이 Redis에서 종료되면서 DB lock wait, connection 사용, transaction rollback 준비 작업이 크게 줄었다. 특히 tail latency 감소가 가장 크다.

## 18.5 V3 결론과 주의점

V3는 품절 비율이 높은 HOT SKU workload에서 Redis Lua gate가 DB offload에 효과적임을 보였다. 다만 Redis 감소 후 DB 작업이 실패하면 양쪽 재고 카운터가 어긋날 수 있으므로, 운영 설계에서는 보상 처리·재고 재동기화·Redis 장애 시 정책을 추가로 검토해야 한다. Redis는 DB 정합성 모델을 제거하는 수단이 아니라, DB까지 도달할 불필요한 품절 요청을 줄이는 성능 계층으로 사용한다.

---

# 19. V4 - Transactional Outbox + Kafka 결과

## 19.1 목적과 설계

V4의 목적은 재고 할당 자체를 Kafka consumer로 넘기는 것이 아니다. 할당 후 발생하는 알림, 배송 연동, 감사 로그, 분석 적재 같은 **후속 작업을 API 요청 경로와 분리하고 이벤트 유실을 방지**하는 것이다.

```text
Allocation API transaction
├─ inventory Atomic Conditional Update
├─ outbound_order / inventory_allocation 저장
└─ outbox_event INSERT (PENDING)
        ↓ commit

OutboxEventPublisher (별도 scheduler)
├─ PENDING / FAILED 이벤트를 id ASC로 최대 100건 조회
├─ Kafka topic: allocation.reserved.v1 발행
└─ 성공 시 PUBLISHED 갱신
        ↓
AllocationReservedConsumer (@KafkaListener)
└─ 메시지 수신 후 후속 처리 담당
```

Publisher는 `@Scheduled(fixedDelayString = "${app.kafka.outbox.publish-delay}")`로 실행되며 설정값은 1,000ms다. `fixedDelay`이므로 정확히 1초마다 시작하는 것이 아니라, 이전 발행 작업이 끝난 뒤 1초 후 다음 polling을 시작한다.

Consumer는 outbox 상태를 바꾸지 않는다. `PUBLISHED` 전환은 Kafka 전송에 성공한 Publisher가 수행한다.

## 19.2 장애 복구 검증

Kafka 컨테이너를 중단한 상태에서, 중복되지 않는 `orderId`와 `requestId`로 할당 API를 호출했다.

```text
Kafka down
→ Allocation API 성공
→ 재고/주문/할당 DB transaction commit
→ outbox_event = PENDING 보존

Kafka restart
→ Publisher가 미발행 event를 조회해 재발행
→ outbox_event = PUBLISHED 전환
→ KafkaListener 소비 로그 확인
```

따라서 Kafka 장애가 재고 할당의 동기 transaction을 실패시키지 않으며, 발행하지 못한 이벤트가 DB에 남아 Kafka 복구 후 처리되는 것을 확인했다.

현재 방식은 at-least-once delivery다. Kafka 전송 성공 후 `PUBLISHED` 갱신 전에 process가 종료되면 동일 이벤트가 재발행될 수 있다. 이후 Consumer는 event ID 또는 business key를 기준으로 멱등 처리해야 한다.

## 19.3 부하 테스트 조건

V3와 완전히 동일한 workload를 사용했다.

```text
300 VUs
3000 shared iterations
HOT SKU 1개
initial stock = 100
quantity = 1
예상: Success 100 / OutOfStock 2900
Redis와 Kafka profile 활성화
```

매 run 전 PostgreSQL과 Redis 재고를 초기화했다. Kafka는 실행 상태로 유지했고, 실행 후 `outbox_event`의 100건이 모두 `PUBLISHED`가 됨을 확인했다.

## 19.4 5회 반복 결과

| Run | Success | OOS | Unexpected Error | RPS | Avg | Median | p90 | p95 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| 1 | 100 | 2900 | 0 | 5716.75 | 35.35ms | 23.36ms | 36.23ms | 41.97ms |
| 2 | 100 | 2900 | 0 | 6496.04 | 29.85ms | 19.32ms | 27.86ms | 39.61ms |
| 3 | 100 | 2900 | 0 | 8378.08 | 30.90ms | 24.16ms | 45.90ms | 46.91ms |
| 4 | 100 | 2900 | 0 | 7273.13 | 29.64ms | 21.89ms | 29.89ms | 42.07ms |
| 5 | 100 | 2900 | 0 | 7952.21 | 31.95ms | 26.34ms | 35.35ms | 39.11ms |

5회 중앙값:

```text
RPS = 7273.13 req/s
Avg = 30.90ms
Median = 23.36ms
p90 = 35.35ms
p95 = 41.97ms
```

## 19.5 V3 대비 해석

| 지표 | V3 Redis Lua | V4 Redis + Outbox/Kafka | 변화 |
|---|---:|---:|---:|
| RPS | 7454.87 | 7273.13 | -2.4% |
| Avg | 29.39ms | 30.90ms | +5.1% |
| Median | 21.31ms | 23.36ms | +9.6% |
| p90 | 33.63ms | 35.35ms | +5.1% |
| p95 | 42.79ms | 41.97ms | -1.9% |

V4는 할당 성공 요청에 JSON 직렬화와 `outbox_event INSERT`가 추가된다. 따라서 V3보다 RPS와 latency가 소폭 불리한 것은 자연스러운 비용이다. 다만 5회 중앙값 기준 RPS 차이는 2.4%, p95는 동등한 수준이며, 정합성과 API 성공률은 유지됐다.

이 workload에서는 3,000건 중 100건만 실제로 할당에 성공해 Outbox를 생성한다. 또한 k6 실행 시간은 Publisher의 1초 polling 간격보다 짧을 수 있다. 그러므로 이 API 성능 실험은 Kafka network 처리 비용보다는 **Outbox INSERT가 요청 경로에 추가한 비용**을 주로 측정한다.

## 19.6 V4 결론

V4는 V3의 Redis fast-fail 및 DB Atomic Update 정합성을 유지하면서, Kafka 장애에도 이벤트를 잃지 않는 Transactional Outbox를 추가했다. API 성능을 유의미하게 훼손하지 않고 후속 처리의 비동기화와 장애 복구 기반을 확보했다.

V5에서 Consumer 멱등성, duplicate event, Publisher retry/backoff 및 DB 기반 Dead Letter 격리, Redis/DB reconciliation을 검증했다.

---

# 20. V5 - Resilience / Idempotency / Recovery 결과

## 20.1 목적

V5의 목표는 처리량을 높이는 것이 아니라, 재시도·중복 메시지·외부 인프라 장애·Redis/DB 불일치 상황에서도 재고 및 이벤트 처리가 안전하게 복구되는지 확인하는 것이다.

```text
중복 HTTP 요청
→ 주문/재고/Outbox가 한 번만 생성되어야 함

중복 Kafka 이벤트
→ Consumer 후속 처리가 한 번만 수행되어야 함

Kafka publish 실패
→ 무한 재시도 대신 backoff 후 DEAD 격리, 이후 수동 replay 가능해야 함

Redis/DB 불일치
→ 자동으로 덮어쓰지 않고 탐지·복구 근거를 제공해야 함
```

## 20.2 API requestId 멱등성

`outbound_order.request_id`의 기존 UNIQUE 제약을 최종 동시성 방어선으로 사용했다. API는 먼저 `requestId`로 기존 주문을 조회한다.

```text
동일 requestId + 동일 orderNo/product/warehouse/quantity
→ 기존 orderId를 HTTP 200으로 반환

동일 requestId + 다른 요청 내용
→ HTTP 409 IDEMPOTENCY_KEY_REUSED
```

사전 조회만으로는 동시 요청 경합을 막을 수 없으므로, DB INSERT에서 `DataIntegrityViolationException`이 발생하면 `requestId`로 기존 주문을 다시 조회해 반환한다. 중복 요청이 Redis 재고를 이미 감소시킨 경우에는 DB transaction이 확정되지 않았으므로 `finally`에서 Redis 감소를 보상한다.

### 5회 동시 중복 요청 결과

조건:

```text
10 VUs
100 shared iterations
매 iteration에서 동일한 orderNo / requestId / product / warehouse / quantity 전송
매 run 전 DB와 Redis 재고 초기화
```

| Run | HTTP 200 | Unexpected Error | orderId Mismatch | RPS | Avg | Median | p90 | p95 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| 1 | 100 | 0 | 0 | 945.10 | 8.30ms | 4.79ms | 13.53ms | 32.29ms |
| 2 | 100 | 0 | 0 | 1345.85 | 5.33ms | 2.41ms | 6.24ms | 28.89ms |
| 3 | 100 | 0 | 0 | 1648.55 | 4.21ms | 1.63ms | 3.70ms | 26.20ms |
| 4 | 100 | 0 | 0 | 1384.23 | 5.14ms | 2.13ms | 9.96ms | 25.59ms |
| 5 | 100 | 0 | 0 | 1603.05 | 3.79ms | 1.17ms | 4.64ms | 24.61ms |

5회 합산:

```text
총 요청 = 500
HTTP failure = 0
idempotent success = 500
unexpected error = 0
orderId mismatch = 0
```

DB와 Redis의 최종 상태도 검증했다.

```text
outbound_order = 1
inventory_allocation = 1
outbox_event = 1
DB reserved_quantity = 1
Redis available quantity = 99
```

이 k6 결과는 V3/V4 throughput과 비교하는 성능 benchmark가 아니다. 최초 한 건만 실제 재고 할당과 Outbox 저장을 수행하고, 나머지는 기존 주문 조회로 완료되는 멱등성 기능 검증이다.

## 20.3 Kafka Consumer 멱등성

Outbox publisher는 `outbox_event.id`를 `outbox-event-id` Kafka header로 전달한다. Consumer는 아래 unique key를 가진 `processed_event` 테이블에 먼저 기록을 시도한다.

```text
UNIQUE(event_id, consumer_name)
```

`INSERT ... ON CONFLICT DO NOTHING`의 affected row count로 최초 처리 여부를 원자적으로 판단한다.

```text
INSERT 성공 (1 row)
→ 최초 소비, 실제 후속 처리 실행

충돌 (0 row)
→ 이미 소비한 이벤트, skip
```

Consumer의 DB 기록과 후속 처리는 하나의 transaction으로 수행한다. 처리 중 예외가 발생하면 `processed_event` 기록도 rollback되어 Kafka 재전달 때 다시 시도할 수 있다. DB commit 뒤 Kafka offset commit 전에 프로세스가 종료되어도, 재전달된 이벤트는 unique key 충돌로 안전하게 skip한다.

동일 Outbox 이벤트의 상태를 의도적으로 `PENDING`으로 되돌려 같은 `outbox_event.id`를 재발행했다. 두 번째 Kafka 메시지에서 `Skipped duplicate AllocationReserved event` 로그를 확인했고, `processed_event`의 `(event_id, consumer_name)` count는 1이었다.

## 20.4 Publisher retry, DB Dead Letter, replay

Kafka publish 실패는 Kafka DLQ topic으로 보낼 수 없다. broker가 중단된 상태에서는 DLQ broker도 사용할 수 없기 때문이다. 따라서 Publisher 실패는 Outbox DB에서 terminal 상태로 격리했다.

```text
PENDING
→ publish 실패
→ FAILED + retry_count 증가 + next_attempt_at 설정
→ 최대 5번째 실패
→ DEAD + next_attempt_at = NULL
```

backoff는 1초, 2초, 4초, 8초로 증가하도록 설정했고 최대 재시도 횟수는 5회다. Kafka producer의 `max.block.ms`를 1초로 설정해 broker metadata 조회 기본 대기(약 60초)가 재시도 간격을 가리는 문제도 제거했다.

Kafka 컨테이너를 중지한 뒤 할당 API를 한 번 호출해 검증했다.

```text
Allocation API 성공, outbox_event 1행 저장
→ retry_count / next_attempt_at이 예상 backoff로 갱신
→ 5번째 실패에서 DEAD
→ next_attempt_at = NULL
→ Kafka 재시작 후에도 자동 재발행되지 않음
```

`POST /api/admin/outbox-events/{eventId}/replay` 관리 API를 추가해 `DEAD` 이벤트만 수동 재발행할 수 있게 했다.

```text
DEAD
→ replay API
→ PENDING, retry_count = 0, next_attempt_at = now
→ Kafka 재발행
→ PUBLISHED
```

Outbox ID는 replay 후에도 유지된다. 따라서 이전에 전달됐던 특수 상황에서도 Consumer의 멱등 키가 동일하게 유지된다. 이 관리 API는 인증이 없는 homelab 검증용이며, 운영 환경에서는 관리자 권한 제어와 replay 감사 이력이 필요하다.

## 20.5 Redis / DB reconciliation

V3의 Redis Lua gate는 Redis 가용 수량을 먼저 감소시키고 DB Atomic Update를 수행한다. 일반적인 runtime exception은 Redis 보상 증가로 처리하지만, process 강제 종료 또는 보상 호출 실패 시 Redis와 DB 장부가 달라질 수 있다.

Reconciliation job은 Redis profile에서 30초마다 모든 inventory에 대해 아래 값을 비교한다.

```text
DB available = on_hand_quantity - reserved_quantity
Redis available = inventory:available:{productId:warehouseId}
```

불일치나 Redis key 누락은 WARN 로그로 남기고 자동 보정은 수행하지 않는다. 활성 요청이 Redis 감소 후 DB commit 전에 있는 순간에는 일시적인 차이가 날 수 있으므로, 실행 중인 트래픽에서 Redis 값을 DB 값으로 즉시 덮어쓰는 것은 위험하다.

검증을 위해 Redis 값만 3 감소시켰다.

```text
DB available = 100
Redis available = 97
difference = -3
→ mismatch WARN 확인
```

이후 DB 장부 값인 100으로 Redis key를 수동 복구했고, 다음 reconciliation job에서 `mismatchCount = 0`을 확인했다.

이 검증은 Redis와 DB가 일치한다고 해서 실물 재고까지 일치함을 의미하지는 않는다. 실물 정합성은 입출고 movement ledger 및 cycle count/실사 결과와 DB 장부를 별도로 대조해야 한다.

## 20.6 V5 결론과 범위

V5는 성능 최적화가 아니라 failure mode를 명시하고 복구 경로를 검증한 단계다. API·Consumer·Publisher·Redis projection 각각에서 중복 또는 장애 시 데이터가 어떻게 보존·재시도·격리·복구되는지 확인했다.

현재 Consumer는 로그만 출력한다. Consumer가 실제 외부 API 호출, 알림, 피킹 생성 같은 부작용을 갖게 되면 해당 작업에도 `eventId`를 멱등 키로 전달하고, 반복 실패 메시지를 Kafka Consumer DLQ topic으로 이동하는 retry/DLQ 정책을 추가해야 한다.
