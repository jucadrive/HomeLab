package com.example.homelab.allocation.api;

import com.example.homelab.allocation.api.dto.ErrorResponse;
import com.example.homelab.allocation.exception.IdempotencyKeyReuseException;
import com.example.homelab.inventory.exception.OutOfStockException;
import com.example.homelab.outbox.exception.OutboxEventNotFoundException;
import com.example.homelab.outbox.exception.OutboxReplayNotAllowedException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(OutOfStockException.class)
    public ResponseEntity<ErrorResponse> handleOutOfStock(
            OutOfStockException e
    ) {
        return ResponseEntity
                .status(HttpStatus.CONFLICT)
                .body(new ErrorResponse(
                        "OUT_OF_STOCK",
                        e.getMessage()
                ));
    }

    @ExceptionHandler(IdempotencyKeyReuseException.class)
    public ResponseEntity<ErrorResponse> handleIdempotencyKeyReuse(
            IdempotencyKeyReuseException e
    ) {
        return ResponseEntity
                .status(HttpStatus.CONFLICT)
                .body(new ErrorResponse(
                        "IDEMPOTENCY_KEY_REUSED",
                        e.getMessage()
                ));
    }

    @ExceptionHandler(OutboxEventNotFoundException.class)
    public ResponseEntity<ErrorResponse> handleOutboxEventNotFound(
            OutboxEventNotFoundException e
    ) {
        return ResponseEntity
                .status(HttpStatus.NOT_FOUND)
                .body(new ErrorResponse(
                        "OUTBOX_EVENT_NOT_FOUND",
                        e.getMessage()
                ));
    }

    @ExceptionHandler(OutboxReplayNotAllowedException.class)
    public ResponseEntity<ErrorResponse> handleOutboxReplayNotAllowed(
            OutboxReplayNotAllowedException e
    ) {
        return ResponseEntity
                .status(HttpStatus.CONFLICT)
                .body(new ErrorResponse(
                        "OUTBOX_REPLAY_NOT_ALLOWED",
                        e.getMessage()
                ));
    }
}
