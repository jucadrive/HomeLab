package com.example.homelab.allocation.exception;

public class OptimisticRetryExhaustedException extends RuntimeException {
    public OptimisticRetryExhaustedException(int maxAttempts, Throwable cause) {
        super("Optimistic lock retry exhausted after " + maxAttempts + " attempts", cause);
    }
}
