-- =========================================================
-- WMS-Lite V0 Naive
-- PostgreSQL
--
-- 목적:
-- 1. Product / Warehouse / Inventory
-- 2. Outbound Order
-- 3. Inventory Allocation
--
-- V0에서는 동시성 제어를 의도적으로 넣지 않는다.
-- Optimistic Lock / Pessimistic Lock / Atomic Update는 V1 이후 실험한다.
-- =========================================================


-- =========================================================
-- 1. PRODUCT
-- 상품(SKU) 마스터
-- =========================================================

CREATE TABLE product
(
    id          BIGSERIAL PRIMARY KEY,
    sku         VARCHAR(50)  NOT NULL,
    name        VARCHAR(100) NOT NULL,
    created_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT uk_product_sku UNIQUE (sku)
);


COMMENT ON TABLE product IS '상품/SKU 마스터';
COMMENT ON COLUMN product.sku IS '재고 관리 단위 상품 코드';


-- =========================================================
-- 2. WAREHOUSE
-- 창고 마스터
-- =========================================================

CREATE TABLE warehouse
(
    id          BIGSERIAL PRIMARY KEY,
    code        VARCHAR(30)  NOT NULL,
    name        VARCHAR(100) NOT NULL,
    created_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT uk_warehouse_code UNIQUE (code)
);


COMMENT ON TABLE warehouse IS '창고 마스터';


-- =========================================================
-- 3. INVENTORY
--
-- on_hand_quantity
--   실제 창고에 물리적으로 존재하는 수량
--
-- reserved_quantity
--   출고 주문에 이미 예약된 수량
--
-- available quantity
--   on_hand_quantity - reserved_quantity
--
-- available_quantity를 별도 컬럼으로 저장하지 않는다.
-- =========================================================

CREATE TABLE inventory
(
    id                  BIGSERIAL PRIMARY KEY,
    product_id          BIGINT      NOT NULL,
    warehouse_id        BIGINT      NOT NULL,

    on_hand_quantity    INTEGER     NOT NULL DEFAULT 0,
    reserved_quantity   INTEGER     NOT NULL DEFAULT 0,

    created_at          TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT fk_inventory_product
        FOREIGN KEY (product_id)
            REFERENCES product (id),

    CONSTRAINT fk_inventory_warehouse
        FOREIGN KEY (warehouse_id)
            REFERENCES warehouse (id),

    -- V0에서는 하나의 창고에 하나의 상품 재고 row만 존재한다고 단순화
    CONSTRAINT uk_inventory_product_warehouse
        UNIQUE (product_id, warehouse_id),

    CONSTRAINT chk_inventory_on_hand_non_negative
        CHECK (on_hand_quantity >= 0),

    CONSTRAINT chk_inventory_reserved_non_negative
        CHECK (reserved_quantity >= 0),

    CONSTRAINT chk_inventory_reserved_not_exceed_on_hand
        CHECK (reserved_quantity <= on_hand_quantity)
);


COMMENT ON TABLE inventory IS '창고별 상품 재고';
COMMENT ON COLUMN inventory.on_hand_quantity IS '실제 물리 재고';
COMMENT ON COLUMN inventory.reserved_quantity IS '출고 주문에 예약된 수량';


-- =========================================================
-- 4. OUTBOUND_ORDER
--
-- V0 단순화:
-- 주문 1건은 상품 1종만 가진다.
--
-- 이후 필요하면:
-- outbound_order
-- outbound_order_item
-- 구조로 확장한다.
-- =========================================================

CREATE TABLE outbound_order
(
    id              BIGSERIAL PRIMARY KEY,

    order_no        VARCHAR(50)  NOT NULL,
    request_id      VARCHAR(100) NOT NULL,

    product_id      BIGINT       NOT NULL,
    warehouse_id    BIGINT       NOT NULL,

    quantity        INTEGER      NOT NULL,

    status          VARCHAR(30)  NOT NULL,

    created_at      TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT uk_outbound_order_no
        UNIQUE (order_no),

    -- API 재전송/중복 요청 방지 실험을 위해 준비
    CONSTRAINT uk_outbound_order_request_id
        UNIQUE (request_id),

    CONSTRAINT fk_outbound_order_product
        FOREIGN KEY (product_id)
            REFERENCES product (id),

    CONSTRAINT fk_outbound_order_warehouse
        FOREIGN KEY (warehouse_id)
            REFERENCES warehouse (id),

    CONSTRAINT chk_outbound_order_quantity_positive
        CHECK (quantity > 0),

    CONSTRAINT chk_outbound_order_status
        CHECK (
            status IN (
                       'CREATED',
                       'ALLOCATED',
                       'CANCELLED'
                )
            )
);


COMMENT ON TABLE outbound_order IS '출고 주문';
COMMENT ON COLUMN outbound_order.request_id IS '중복 요청 식별용 ID';


-- =========================================================
-- 5. INVENTORY_ALLOCATION
--
-- 어떤 주문이 어느 Inventory를 몇 개 예약했는지 기록한다.
-- =========================================================

CREATE TABLE inventory_allocation
(
    id              BIGSERIAL PRIMARY KEY,

    order_id        BIGINT      NOT NULL,
    inventory_id    BIGINT      NOT NULL,

    quantity        INTEGER     NOT NULL,
    status          VARCHAR(30) NOT NULL,

    created_at      TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      TIMESTAMP   NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT fk_inventory_allocation_order
        FOREIGN KEY (order_id)
            REFERENCES outbound_order (id),

    CONSTRAINT fk_inventory_allocation_inventory
        FOREIGN KEY (inventory_id)
            REFERENCES inventory (id),

    CONSTRAINT chk_inventory_allocation_quantity_positive
        CHECK (quantity > 0),

    CONSTRAINT chk_inventory_allocation_status
        CHECK (
            status IN (
                       'RESERVED',
                       'RELEASED'
                )
            )
);


COMMENT ON TABLE inventory_allocation IS
    '출고 주문과 실제 재고 간 예약/할당 내역';


-- =========================================================
-- INDEX
--
-- V0에서는 실무적으로 너무 당연한 FK 조회용 인덱스만 최소한 사용한다.
-- V2에서 Index 실험을 할 예정이므로
-- 성능용 복합 Index를 여기서 과도하게 만들지 않는다.
-- =========================================================

CREATE INDEX idx_inventory_product_id
    ON inventory (product_id);

CREATE INDEX idx_inventory_warehouse_id
    ON inventory (warehouse_id);

CREATE INDEX idx_outbound_order_product_id
    ON outbound_order (product_id);

CREATE INDEX idx_outbound_order_warehouse_id
    ON outbound_order (warehouse_id);

CREATE INDEX idx_inventory_allocation_order_id
    ON inventory_allocation (order_id);

CREATE INDEX idx_inventory_allocation_inventory_id
    ON inventory_allocation (inventory_id);