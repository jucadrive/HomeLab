package com.example.homelab.inventory.exception;

public class OutOfStockException extends RuntimeException {
    public OutOfStockException() {
        super("가용 재고가 부족합니다.");
    }
}
