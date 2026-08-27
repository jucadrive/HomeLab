package com.example.homelab.inventory.domain;

import com.example.homelab.inventory.exception.OutOfStockException;
import com.example.homelab.product.domain.Product;
import com.example.homelab.warehouse.domain.Warehouse;
import jakarta.persistence.*;
import lombok.Getter;

@Entity
@Table(
        name = "inventory",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_inventory_product_warehouse",
                columnNames = {"product_id", "warehouse_id"}
        )
)
@Getter
public class Inventory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Version
    @Column(nullable = false)
    private Long version;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "product_id")
    private Product product;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "warehouse_id")
    private Warehouse warehouse;

    @Column(name = "on_hand_quantity", nullable = false)
    private int onHandQuantity;

    @Column(name = "reserved_quantity", nullable = false)
    private int reservedQuantity;

    protected Inventory() {

    }

    public int availableQuantity() {
        return onHandQuantity - reservedQuantity;
    }

    public void reserve(int quantity) {

        if (quantity <= 0) {
            throw new IllegalArgumentException(
                    "예약 수량은 1 이상이어야 합니다."
            );
        }

        if (availableQuantity() < quantity) {
            throw new OutOfStockException();
        }

        this.reservedQuantity += quantity;
    }
}
