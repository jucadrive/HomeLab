package com.example.homelab.allocation.domain;

import com.example.homelab.inventory.domain.Inventory;
import com.example.homelab.order.domain.OutboundOrder;
import jakarta.persistence.*;
import lombok.Getter;

@Entity
@Table(name = "inventory_allocation")
@Getter
public class InventoryAllocation {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id")
    private OutboundOrder order;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "inventory_id")
    private Inventory inventory;

    @Column(nullable = false)
    private int quantity;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AllocationStatus status;

    protected InventoryAllocation() {

    }

    public static InventoryAllocation reserve(
            OutboundOrder order,
            Inventory inventory,
            int quantity
    ) {
        InventoryAllocation allocation = new InventoryAllocation();

        allocation.order = order;
        allocation.inventory = inventory;
        allocation.quantity = quantity;
        allocation.status = AllocationStatus.RESERVED;

        return allocation;
    }
}
