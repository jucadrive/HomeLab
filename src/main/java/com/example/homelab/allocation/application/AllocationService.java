package com.example.homelab.allocation.application;

import com.example.homelab.allocation.domain.InventoryAllocation;
import com.example.homelab.allocation.event.AllocationReservedPayload;
import com.example.homelab.allocation.repository.AllocationRepository;
import com.example.homelab.inventory.domain.Inventory;
import com.example.homelab.inventory.exception.OutOfStockException;
import com.example.homelab.inventory.repository.InventoryRepository;
import com.example.homelab.order.domain.OutboundOrder;
import com.example.homelab.order.repository.OutboundOrderRepository;
import com.example.homelab.outbox.domain.OutboxEvent;
import com.example.homelab.outbox.repository.OutboxEventRepository;
import com.example.homelab.product.domain.Product;
import com.example.homelab.product.repository.ProductRepository;
import com.example.homelab.warehouse.domain.Warehouse;
import com.example.homelab.warehouse.repository.WarehouseRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
@RequiredArgsConstructor
public class AllocationService {

    private final ProductRepository productRepository;
    private final WarehouseRepository warehouseRepository;
    private final InventoryRepository inventoryRepository;
    private final OutboundOrderRepository outboundOrderRepository;
    private final AllocationRepository allocationRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final ObjectMapper objectMapper;

    @Transactional
    public Long allocate(AllocateCommand command) {

        int updatedRows = inventoryRepository.reserveAtomically(
                        command.productId(),
                        command.warehouseId(),
                        command.quantity()
                );

        if (updatedRows == 0) {
            throw new OutOfStockException();
        }

        Long inventoryId = inventoryRepository
                .findByProductIdAndWarehouseId(
                        command.productId(),
                        command.warehouseId()
                )
                .orElseThrow();

        Product product = productRepository.getReferenceById(command.productId());
        Warehouse warehouse = warehouseRepository.getReferenceById(command.warehouseId());
        Inventory inventory = inventoryRepository.getReferenceById(inventoryId);

        OutboundOrder order = OutboundOrder.create(
                command.orderNo(),
                command.requestId(),
                product,
                warehouse,
                command.quantity()
        );

        // INSERT 전에 상태를 변경해서 dirty-checking UPDATE를 막는다.
        order.allocate();
        outboundOrderRepository.save(order);

        InventoryAllocation allocation = InventoryAllocation.reserve(
                order,
                inventory,
                command.quantity()
        );
        allocationRepository.save(allocation);

        AllocationReservedPayload payload = new AllocationReservedPayload(
                order.getId(),
                allocation.getId(),
                inventoryId,
                command.productId(),
                command.warehouseId(),
                command.quantity(),
                command.requestId()
        );

        outboxEventRepository.save(
                OutboxEvent.pending(
                        "OUTBOUND_ORDER",
                        order.getId(),
                        "AllocationReserved",
                        toJson(payload)
                )
        );

        return order.getId();
    }

    private String toJson(AllocationReservedPayload payload) {
        return objectMapper.writeValueAsString(payload);
    }
}
