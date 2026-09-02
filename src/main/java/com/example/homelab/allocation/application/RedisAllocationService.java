package com.example.homelab.allocation.application;

import com.example.homelab.inventory.exception.OutOfStockException;
import com.example.homelab.inventory.redis.RedisInventoryReservationService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class RedisAllocationService {

    private final RedisInventoryReservationService redisReservationService;
    private final AllocationService allocationService;

    public Long allocate(AllocateCommand command) {
        if (!redisReservationService.reserve(
                command.productId(),
                command.warehouseId(),
                command.quantity()
        )) {
            throw new OutOfStockException();
        }

        try {
            return allocationService.allocate(command);
        } catch (RuntimeException e) {
            redisReservationService.release(
                    command.productId(),
                    command.warehouseId(),
                    command.quantity()
            );
            throw e;
        }
    }
}
