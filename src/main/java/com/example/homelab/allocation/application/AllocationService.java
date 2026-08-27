package com.example.homelab.allocation.application;

import com.example.homelab.allocation.domain.InventoryAllocation;
import com.example.homelab.allocation.repository.AllocationRepository;
import com.example.homelab.inventory.domain.Inventory;
import com.example.homelab.inventory.repository.InventoryRepository;
import com.example.homelab.order.domain.OutboundOrder;
import com.example.homelab.order.repository.OutboundOrderRepository;
import com.example.homelab.product.domain.Product;
import com.example.homelab.product.repository.ProductRepository;
import com.example.homelab.warehouse.domain.Warehouse;
import com.example.homelab.warehouse.repository.WarehouseRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AllocationService {

    private final ProductRepository productRepository;
    private final WarehouseRepository warehouseRepository;
    private final InventoryRepository inventoryRepository;
    private final OutboundOrderRepository outboundOrderRepository;
    private final AllocationRepository allocationRepository;

    @Transactional
    public Long allocate(AllocateCommand command) {
        Product product = productRepository.findById(command.productId()).orElseThrow();
        Warehouse warehouse = warehouseRepository.findById(command.warehouseId()).orElseThrow();

        /*
         * V0 Naive
         *
         * 그냥 SELECT
         * Lock 없음
         */
        Inventory inventory = inventoryRepository
                .findByProductIdAndWarehouseIdForUpdate(
                        command.productId(),
                        command.warehouseId()
                )
                .orElseThrow();

        OutboundOrder order = OutboundOrder.create(
                command.orderNo(),
                command.requestId(),
                product,
                warehouse,
                command.quantity()
        );

        outboundOrderRepository.save(order);

        /*
         * 핵심 Domain Logic
         *
         * 하지만 동시성 제어는 없다.
         */
        inventory.reserve(command.quantity());

        InventoryAllocation allocation = InventoryAllocation.reserve(
                order,
                inventory,
                command.quantity()
        );

        allocationRepository.save(allocation);

        order.allocate();

        return order.getId();
    }
}
