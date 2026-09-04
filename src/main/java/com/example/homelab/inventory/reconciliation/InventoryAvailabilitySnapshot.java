package com.example.homelab.inventory.reconciliation;

public record InventoryAvailabilitySnapshot(
        Long inventoryId,
        Long productId,
        Long warehouseId,
        int databaseAvailableQuantity
) {
}
