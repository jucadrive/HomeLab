package com.example.homelab.inventory.redis;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class RedisInventoryReservationService {

    private static final DefaultRedisScript<Long> RESERVE_SCRIPT =
            new DefaultRedisScript<>("""
                local available = redis.call('GET', KEYS[1])

                if not available then
                    return -1
                end

                if tonumber(available) < tonumber(ARGV[1]) then
                    return 0
                end

                redis.call('DECRBY', KEYS[1], ARGV[1])
                return 1
                """, Long.class);

    private final StringRedisTemplate redisTemplate;

    public boolean reserve(Long productId, Long warehouseId, int quantity) {
        Long result = redisTemplate.execute(
                RESERVE_SCRIPT,
                List.of(key(productId, warehouseId)),
                String.valueOf(quantity)
        );

        if (result == null || result == -1) {
            throw new IllegalStateException("Redis inventory counter is not initialized");
        }

        return result == 1;
    }

    public void release(Long productId, Long warehouseId, int quantity) {
        redisTemplate.opsForValue().increment(
                key(productId, warehouseId),
                quantity
        );
    }

    public Optional<Long> findAvailableQuantity(Long productId, Long warehouseId) {
        String value = redisTemplate.opsForValue().get(
                key(productId, warehouseId)
        );

        if (value == null) {
            return Optional.empty();
        }

        return Optional.of(Long.parseLong(value));
    }

    private String key(Long productId, Long warehouseId) {
        return "inventory:available:{" + productId + ":" + warehouseId + "}";
    }
}
