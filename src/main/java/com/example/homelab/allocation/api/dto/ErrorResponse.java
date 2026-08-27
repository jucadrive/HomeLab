package com.example.homelab.allocation.api.dto;

public record ErrorResponse(
        String code,
        String message
) {
}
