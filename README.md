# WMS-lite Inventory Allocation Performance Lab

> HOT SKU 재고 할당의 동시성 오류를 재현하고, **정합성·성능·장애 복구**를 단계적으로 검증한 Spring Boot 성능 실험 프로젝트

`Java 25` · `Spring Boot 4` · `PostgreSQL` · `Redis` · `Kafka` · `k6` · `Flyway`

## 한눈에 보기

재고 100개에 동시에 1,000건의 요청을 보냈을 때, 최초 구현은 840건의 할당을 성공시켰습니다. 물리 재고보다 **740건을 더 할당**한 Lost Update 문제였습니다.

이 프로젝트는 단순히 락 하나를 추가하는 대신, 동일한 부하 조건에서 여러 전략을 측정하고 다음 순서로 설계를 발전시켰습니다.

```text
V0  Naive Read-Modify-Write
    └─ 840 Success / 740 Over-allocation 재현

V1  Optimistic · Pessimistic · Atomic Conditional Update 비교
    └─ Atomic Update 선택: 정합성 + 가장 높은 warm throughput

V2  DB round trip 축소
    └─ V1 Atomic 대비 RPS +39.7%, p95 -33.8%

V3  Redis Lua 재고 게이트
    └─ 300 VU 기준 V2 대비 RPS +44.6%, p95 -83.7%

V4  Transactional Outbox + Kafka
    └─ 이벤트 유실 방지, V3 대비 API RPS 차이 -2.4%

V5  Idempotency · Retry/DEAD · Replay · Reconciliation
    └─ 중복 요청/이벤트 및 인프라 장애의 복구 경로 검증
```

| 질문 | 검증 결과 |
|---|---|
| 동시 요청에서 초과 할당을 막을 수 있는가? | Atomic Conditional Update로 `100 Success / 900 OOS / 0 Over-allocation` 달성 |
| HOT SKU 품절 요청이 DB를 과도하게 점유하는가? | Redis Lua로 2,900건의 품절 요청을 DB 이전에 차단 |
| Kafka 장애 시 이벤트를 잃지 않는가? | Outbox `PENDING → PUBLISHED`, 실패 시 `DEAD` 격리 및 수동 replay 검증 |
| 재시도/중복 메시지가 데이터를 중복 생성하는가? | 500개 동일 API 요청과 재발행 Kafka 이벤트에서 중복 생성 0건 |

---

## 문제를 푼 방식

```text
                         ┌──────────────────────────────────────┐
Client                   │            PostgreSQL                │
  │                      │ inventory / order / allocation       │
  │ Allocation request   │ outbox_event / processed_event        │
  ▼                      └──────────────────────────────────────┘
Redis Lua gate ───────► DB Atomic Update ─────► Outbox PENDING
  │ OOS fast-fail                 │                       │
  └───────────────────────────────┘                       ▼
                                                    Kafka Publisher
                                                            │
                                                            ▼
                                                    Kafka Consumer
                                                    (idempotent)
```

### 설계 원칙

- **DB가 최종 재고 장부**: Redis는 품절 fast-fail용 가용 재고 projection이다.
- **검증과 변경을 하나의 SQL로**: `UPDATE ... WHERE reserved + quantity <= on_hand`의 affected row count로 예약 성공을 판정한다.
- **이벤트는 DB transaction과 함께 기록**: 주문/할당 commit과 Outbox INSERT를 묶어 dual-write 유실을 막는다.
- **at-least-once를 전제**: Consumer는 `UNIQUE(event_id, consumer_name)`으로 중복 이벤트를 skip한다.
- **자동 복구보다 안전한 탐지 우선**: Redis/DB 불일치는 경고·검증 후 복구하며, 활성 요청 중 Redis를 무조건 덮어쓰지 않는다.

---

## 핵심 성과

### 1. 정합성을 깨지 않고 Atomic Update 선택

V1에서 동일한 100 VU / 1,000 요청 조건으로 세 동시성 전략을 비교했습니다.

| 전략 | Business outcome | Warm RPS 평균 | Warm p95 평균 | 선택 |
|---|---|---:|---:|---|
| Optimistic Lock + Retry | 100 Success / 약 220 Retry Exhausted / 약 680 OOS | 2,199.60 | **114.73ms** | - |
| Pessimistic Lock | 100 Success / 900 OOS | 1,175.17 | 209.67ms | - |
| **Atomic Conditional Update** | **100 Success / 900 OOS / 0 Over-allocation** | **2,559.93** | 232.13ms | **선택** |

Atomic Update는 HOT row에 DB 내부 row lock이 존재한다는 사실은 유지하면서도, 별도의 조회-계산-갱신 race 없이 실제 business outcome을 반환합니다.

### 2. DB 최적화와 Redis offload의 효과를 수치로 확인

| 비교 조건 | 기준 | 개선 후 | 결과 |
|---|---:|---:|---:|
| V1 Atomic → V2 DB Optimization | 2,420.09 RPS | 3,380.82 RPS | **+39.7%** |
| V1 Atomic → V2 DB Optimization | p95 225.47ms | p95 149.28ms | **-33.8%** |
| V2 → V3 Redis Lua, 300 VU / 3,000 요청 | 5,155.94 RPS | 7,454.87 RPS | **+44.6%** |
| V2 → V3 Redis Lua, 300 VU / 3,000 요청 | p95 262.18ms | p95 42.79ms | **-83.7%** |
| V3 → V4 Outbox/Kafka, 300 VU / 3,000 요청 | 7,454.87 RPS | 7,273.13 RPS | -2.4% |

V4에서 얻은 결론은 “Kafka가 요청 처리 성능을 올린다”가 아닙니다. Outbox INSERT라는 작은 API 비용으로, 후속 이벤트 처리의 유실 방지와 장애 복구 기반을 얻었다는 것입니다.

### 3. 기능이 아닌 실패 경로까지 검증

| 시나리오 | 기대 결과 | 검증 결과 |
|---|---|---|
| 동일 `requestId` 500회 동시 요청 | 주문·할당·Outbox 1건 | HTTP 실패 0, 중복 생성 0 |
| 같은 Kafka 이벤트 재발행 | Consumer 후속 처리 1회 | `processed_event` 1건, duplicate skip |
| Kafka broker 중단 | API 결과와 이벤트 기록 보존 | 할당 성공, Outbox `PENDING` 보존 |
| 반복 publish 실패 | 무한 retry 방지 | 1/2/4/8초 backoff 후 5회째 `DEAD` |
| `DEAD` 이벤트 복구 | 운영자 재발행 가능 | replay API 후 `PUBLISHED` 전환 |
| Redis 값만 변조 | 장부 불일치 탐지 | DB 100 / Redis 97 mismatch 경고 확인 |

---

## 프로젝트 탐색

`master`는 V0 Naive baseline을 보존합니다. 각 개선 단계의 코드는 별도 branch에서 확인할 수 있습니다.

```text
master                         V0 naive baseline + public README
├─ experiment/v1-optimistic    Optimistic Lock / retry
├─ experiment/v1-pessimistic   Pessimistic Lock
├─ experiment/v1-atomic        Atomic Conditional Update
├─ experiment/v2-db-optimized  SQL round trip reduction
├─ experiment/v3-redis         Redis Lua inventory gate
├─ experiment/v4-kafka-outbox  Transactional Outbox + Kafka
└─ experiment/v5-resilience-idempotency
                               Idempotency / retry / replay / reconciliation
```

자세한 실험 원본과 모든 run 수치는 [V5 handoff document](https://github.com/jucadrive/HomeLab/blob/experiment/v5-resilience-idempotency/wms-lite-performance-lab-handoff.md)에서 확인할 수 있습니다.

<details>
<summary><strong>상세 보기: V0에서 V5까지의 실험 기록</strong></summary>

<br />

### V0 — Lost Update 재현

```text
재고 = 100
동시 요청 = 1,000

결과
├─ HTTP business success = 840
├─ inventory.reserved_quantity = 100
├─ InventoryAllocation 합계 = 840
└─ Over-allocation = 740
```

문제는 740개의 allocation이 사라진 것이 아니라, 여러 transaction이 같은 재고 수량을 읽어 갱신하면서 Inventory의 `reserved_quantity` UPDATE가 서로 덮어쓴 Lost Update다.

### V1 — 세 동시성 전략 비교

모든 전략은 100 VU, 1,000 shared iterations, 초기 재고 100, HOT SKU 1개 조건에서 5회 반복했다.

| 전략 | 5회 Median RPS | 5회 Median Avg | 5회 Median p95 | 특성 |
|---|---:|---:|---:|---|
| Optimistic + Retry | 2,237.88 | 42.56ms | **113.33ms** | conflict가 retry exhausted로 끝날 수 있음 |
| Pessimistic | 1,166.09 | 81.69ms | 200.80ms | HOT row에서 transaction이 직렬화됨 |
| Atomic Update | **2,420.09** | **38.84ms** | 225.47ms | 정확한 business outcome과 높은 throughput |

선택한 SQL의 핵심은 아래와 같다.

```sql
UPDATE inventory
SET reserved_quantity = reserved_quantity + :quantity
WHERE product_id = :productId
  AND warehouse_id = :warehouseId
  AND reserved_quantity + :quantity <= on_hand_quantity;
```

Affected row가 1이면 예약 성공, 0이면 OutOfStock이다.

### V2 — DB Optimization

성공 경로의 불필요한 entity SELECT와 주문 상태 UPDATE를 제거했다.

```text
변경 전
UPDATE inventory → SELECT product → SELECT warehouse → SELECT inventory
→ INSERT outbound_order → INSERT allocation → UPDATE outbound_order

변경 후
UPDATE inventory → SELECT inventory.id
→ INSERT outbound_order → INSERT allocation
```

`EXPLAIN (ANALYZE, BUFFERS)`에서 작은 inventory table이 Seq Scan을 택한 것은 이상 현상이 아니었다. 4행 테이블에서는 기존 복합 unique index보다 한 page scan 비용이 낮았고, 실제 병목은 index 부재가 아닌 HOT row 경쟁과 transaction 작업량이었다.

### V3 — Redis Lua inventory gate

```text
Redis Lua
├─ 가용 재고 확인
├─ 가능하면 DECRBY
└─ 부족하면 DB 접근 전 OutOfStock

성공 요청만 DB Atomic Update + 주문/할당 저장
```

300 VU / 3,000 요청 중 2,900개의 품절 요청을 DB 이전에 종료해 DB lock wait와 connection 사용량을 낮췄다. Redis 감소 뒤 DB transaction이 실패하면 불일치 가능성이 있으므로, V5에서 보상·reconciliation을 추가했다.

### V4 — Transactional Outbox + Kafka

```text
Allocation transaction
├─ inventory Atomic Update
├─ order / allocation INSERT
└─ outbox_event PENDING INSERT

Publisher polling
├─ PENDING / FAILED를 id ASC로 조회
├─ Kafka publish
└─ PUBLISHED 전환
```

Kafka를 중단해도 재고 할당 API와 DB transaction은 성공하고, 이벤트는 `PENDING`으로 보존된다. Kafka 복구 후 Publisher가 발행하여 `PUBLISHED`로 전환되는 것을 검증했다.

### V5 — Resilience / Idempotency / Recovery

#### API 멱등성

`requestId`로 기존 주문을 반환하고, 같은 키를 다른 요청에 쓰면 `409 IDEMPOTENCY_KEY_REUSED`를 반환한다. 사전 조회 경쟁은 DB `UNIQUE(request_id)`와 `DataIntegrityViolationException` 후 재조회로 마무리한다.

#### Consumer 멱등성

Publisher는 `outbox_event.id`를 Kafka header로 전달한다. Consumer는 아래 제약으로 최초 처리만 통과시킨다.

```sql
UNIQUE (event_id, consumer_name)
```

```sql
INSERT INTO processed_event (...)
ON CONFLICT (event_id, consumer_name) DO NOTHING;
```

#### Publisher retry / DEAD / replay

Kafka broker가 중단되면 publisher는 다음 시점에만 재시도한다.

```text
FAILED #1: +1s
FAILED #2: +2s
FAILED #3: +4s
FAILED #4: +8s
FAILED #5: DEAD
```

`DEAD`는 Kafka broker가 없는 상황에서 Kafka DLQ topic으로 보낼 수 없기 때문에 사용하는 DB 기반 terminal queue다. `POST /api/admin/outbox-events/{eventId}/replay`로 `DEAD → PENDING` 전환 후 재발행한다.

#### Redis / DB reconciliation

30초마다 아래 두 값을 비교한다.

```text
DB available    = on_hand_quantity - reserved_quantity
Redis available = inventory:available:{productId:warehouseId}
```

불일치는 경고하고 자동으로 덮어쓰지 않는다. 활성 transaction의 Redis 감소와 DB commit 사이에는 정상적인 순간 차이가 발생할 수 있기 때문이다.

</details>

<details>
<summary><strong>상세 보기: 재현 방법</strong></summary>

<br />

### 실행 환경

```text
PostgreSQL
Redis
Kafka
Java 25
k6
```

각 단계 branch의 `application-redis.yaml`, `application-kafka.yaml` 및 Flyway migration을 기준으로 인프라를 실행한다.

### 대표 부하 테스트

```powershell
# V2: DB optimization
k6 run --summary-export .\load-test\results\v2-run-1.json .\load-test\wms-v2-db-optimized.js

# V3: Redis inventory gate
k6 run --summary-export .\load-test\results\v3-run-1.json .\load-test\wms-v3-redis.js

# V4: Redis + Transactional Outbox/Kafka
k6 run --summary-export .\load-test\results\v4-run-1.json .\load-test\wms-v4-kafka-outbox.js

# V5: 동일 requestId 동시 중복 요청
k6 run --summary-export .\load-test\results\v5-idempotency-run-1.json .\load-test\wms-v5-idempotency.js
```

성능 비교 전에는 매 run마다 DB 주문/할당/Outbox 상태와 Redis 재고 키를 초기화한다. V5 멱등성 테스트는 성능 경쟁이 아니라, 동일 요청이 실제로 한 번만 처리되는지 검증하는 기능 테스트다.

</details>

---

## What I learned

- 동시성 제어는 “어떤 락을 쓰는가”만의 문제가 아니라, 실패 요청의 fast-fail 위치와 transaction 작업량까지 포함한 설계 문제다.
- 성능 결과는 정합성과 분리해서 해석할 수 없다. 가장 빠른 V0는 Lost Update 때문에 비즈니스적으로 실패한 구현이었다.
- Redis는 DB를 대체하는 재고 원장이 아니라, HOT SKU 품절 요청의 DB 진입을 줄이는 projection으로 다뤄야 한다.
- Kafka는 재고 할당 요청을 자동으로 빠르게 만드는 도구가 아니라, 후속 처리를 분리하고 장애 시에도 이벤트를 보존하는 도구다.
- at-least-once 전달에서는 Producer retry보다 Consumer 멱등성과 운영 가능한 recovery path가 더 중요하다.
