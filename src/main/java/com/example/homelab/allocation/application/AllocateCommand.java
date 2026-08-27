package com.example.homelab.allocation.application;

public record AllocateCommand(
        String orderNo,
        String requestId,
        Long productId,
        Long warehouseId,
        int quantity
) {
}
