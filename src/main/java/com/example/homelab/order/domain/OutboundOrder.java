package com.example.homelab.order.domain;

import com.example.homelab.product.domain.Product;
import com.example.homelab.warehouse.domain.Warehouse;
import jakarta.persistence.*;
import lombok.Getter;

@Entity
@Table(name = "outbound_order")
@Getter
public class OutboundOrder {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "order_no", nullable = false, unique = true)
    private String orderNo;

    @Column(name = "request_id", nullable = false, unique = true)
    private String requestId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "product_id")
    private Product product;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "warehouse_id")
    private Warehouse warehouse;

    @Column(nullable = false)
    private int quantity;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private OutboundOrderStatus status;

    protected OutboundOrder() {

    }

    public static OutboundOrder create(
            String orderNo,
            String requestId,
            Product product,
            Warehouse warehouse,
            int quantity
    ) {
        OutboundOrder order = new OutboundOrder();

        order.orderNo = orderNo;
        order.requestId = requestId;
        order.product = product;
        order.warehouse = warehouse;
        order.quantity = quantity;
        order.status = OutboundOrderStatus.CREATED;

        return order;
    }

    public void allocate() {
        if (status != OutboundOrderStatus.CREATED) {
            throw new IllegalStateException(
                    "CREATED 상태의 주문만 할당할 수 있습니다."
            );
        }

        this.status = OutboundOrderStatus.ALLOCATED;
    }
}
