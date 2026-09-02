package com.example.homelab.allocation.event;

public record AllocationReservedPayload(
        Long orderId,
        Long allocationId,
        Long inventoryId,
        Long productId,
        Long warehouseId,
        int quantity,
        String requestId
) {
}
