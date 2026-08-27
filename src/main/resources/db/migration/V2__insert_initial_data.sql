-- =========================================================
-- WMS-Lite V0 초기 더미 데이터
-- =========================================================


-- =========================================================
-- 1. WAREHOUSE
-- =========================================================

INSERT INTO warehouse (
    code,
    name
)
VALUES
    ('WH-SEOUL-01', '서울 테스트 물류센터');


-- =========================================================
-- 2. PRODUCT
-- =========================================================

INSERT INTO product (
    sku,
    name
)
VALUES
    ('SKU-001', '테스트 러닝화'),
    ('SKU-002', '테스트 등산스틱'),
    ('SKU-003', '테스트 등산배낭'),
    ('SKU-HOT-001', '동시성 테스트 인기상품');


-- =========================================================
-- 3. INVENTORY
--
-- HOT 상품:
-- 동시성 테스트용
-- 초기 재고 100개
-- =========================================================

INSERT INTO inventory (
    product_id,
    warehouse_id,
    on_hand_quantity,
    reserved_quantity
)
SELECT
    p.id,
    w.id,
    1000,
    0
FROM product p
         CROSS JOIN warehouse w
WHERE p.sku = 'SKU-001'
  AND w.code = 'WH-SEOUL-01';


INSERT INTO inventory (
    product_id,
    warehouse_id,
    on_hand_quantity,
    reserved_quantity
)
SELECT
    p.id,
    w.id,
    500,
    0
FROM product p
         CROSS JOIN warehouse w
WHERE p.sku = 'SKU-002'
  AND w.code = 'WH-SEOUL-01';


INSERT INTO inventory (
    product_id,
    warehouse_id,
    on_hand_quantity,
    reserved_quantity
)
SELECT
    p.id,
    w.id,
    300,
    0
FROM product p
         CROSS JOIN warehouse w
WHERE p.sku = 'SKU-003'
  AND w.code = 'WH-SEOUL-01';


-- ---------------------------------------------------------
-- 가장 중요한 동시성 테스트용 재고
--
-- 초기 수량 = 100
--
-- 정상적인 시스템이라면
-- 1개씩 1,000개 동시 요청 시:
--
-- 성공 = 100
-- 실패 = 900
-- reserved_quantity = 100
-- ---------------------------------------------------------

INSERT INTO inventory (
    product_id,
    warehouse_id,
    on_hand_quantity,
    reserved_quantity
)
SELECT
    p.id,
    w.id,
    100,
    0
FROM product p
         CROSS JOIN warehouse w
WHERE p.sku = 'SKU-HOT-001'
  AND w.code = 'WH-SEOUL-01';