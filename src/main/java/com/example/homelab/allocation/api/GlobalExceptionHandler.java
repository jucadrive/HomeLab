package com.example.homelab.allocation.api;

import com.example.homelab.allocation.api.dto.ErrorResponse;
import com.example.homelab.allocation.exception.OptimisticRetryExhaustedException;
import com.example.homelab.inventory.exception.OutOfStockException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(OptimisticLockingFailureException.class)
    public ResponseEntity<ErrorResponse> handleOptimisticLock(OptimisticLockingFailureException e) {
        return ResponseEntity
                .status(HttpStatus.CONFLICT)
                .body(new ErrorResponse(
                        "OPTIMISTIC_LOCK_CONFLICT",
                        "다른 요청에 의해 재고가 변경되었습니다."
                ));
    }

    @ExceptionHandler(OutOfStockException.class)
    public ResponseEntity<ErrorResponse> handleOutOfStock(OutOfStockException e) {
        return ResponseEntity
                .status(HttpStatus.CONFLICT)
                .body(new ErrorResponse(
                        "OUT_OF_STOCK",
                        e.getMessage()
                ));
    }

    @ExceptionHandler(OptimisticRetryExhaustedException.class)
    public ResponseEntity<ErrorResponse> handleRetryExhausted(
            OptimisticRetryExhaustedException e
    ) {
        return ResponseEntity
                .status(HttpStatus.CONFLICT)
                .body(new ErrorResponse(
                        "OPTIMISTIC_RETRY_EXHAUSTED",
                        e.getMessage()
                ));
    }
}
