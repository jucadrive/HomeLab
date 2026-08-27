package com.example.homelab.allocation.api.dto;

public record AllocateRequest(
        String orderNo,
        String requestId,
        Long productId,
        Long warehouseId,
        int quantity
) {
}
