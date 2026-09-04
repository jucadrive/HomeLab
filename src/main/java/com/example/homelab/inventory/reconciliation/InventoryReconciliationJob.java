package com.example.homelab.inventory.reconciliation;

import com.example.homelab.inventory.redis.RedisInventoryReservationService;
import com.example.homelab.inventory.repository.InventoryRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

@Component
@Profile("redis")
@RequiredArgsConstructor
@Slf4j
public class InventoryReconciliationJob {

    private final InventoryRepository inventoryRepository;
    private final RedisInventoryReservationService redisReservationService;

    @Scheduled(fixedDelayString = "${app.inventory.reconciliation.fixed-delay}")
    public void reconcile() {
        List<InventoryAvailabilitySnapshot> inventories = inventoryRepository.findAllAvailabilitySnapshots();

        int mismatchCount = 0;

        for (InventoryAvailabilitySnapshot inventory: inventories) {
            Optional<Long> redisAvailable = redisReservationService.findAvailableQuantity(
                    inventory.productId(),
                    inventory.warehouseId()
            );

            if (redisAvailable.isEmpty()) {
                mismatchCount++;

                log.warn(
                        "Inventory reconciliation mismatch. reason=REDIS_KEY_MISSING, inventoryId={}, productId={}, warehouseId={}, databaseAvailable={}",
                        inventory.inventoryId(),
                        inventory.productId(),
                        inventory.warehouseId(),
                        inventory.databaseAvailableQuantity()
                );
                continue;
            }

            if (redisAvailable.get() != inventory.databaseAvailableQuantity()) {
                mismatchCount++;

                log.warn(
                        "Inventory reconciliation mismatch. inventoryId={}, productId={}, warehouseId={}, databaseAvailable={}, redisAvailable={}, difference={}",
                        inventory.inventoryId(),
                        inventory.productId(),
                        inventory.warehouseId(),
                        inventory.databaseAvailableQuantity(),
                        redisAvailable.get(),
                        redisAvailable.get()
                                - inventory.databaseAvailableQuantity()
                );
            }
        }

        log.info(
                "Inventory reconciliation completed. checked={}, mismatchCount={}",
                inventories.size(),
                mismatchCount
        );
    }
}
