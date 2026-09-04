package com.example.homelab.allocation.exception;

public class IdempotencyKeyReuseException extends RuntimeException {

    public IdempotencyKeyReuseException(String requestId) {
        super("requestId가 다른 요청에 이미 사용되었습니다. requestId=" + requestId);
    }
}
