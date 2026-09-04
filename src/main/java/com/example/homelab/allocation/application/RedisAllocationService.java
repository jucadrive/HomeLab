package com.example.homelab.allocation.application;

import com.example.homelab.allocation.exception.IdempotencyKeyReuseException;
import com.example.homelab.inventory.exception.OutOfStockException;
import com.example.homelab.inventory.redis.RedisInventoryReservationService;
import com.example.homelab.order.domain.OutboundOrder;
import com.example.homelab.order.repository.OutboundOrderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.util.Optional;

@Service
@RequiredArgsConstructor
public class RedisAllocationService {

    private final RedisInventoryReservationService redisReservationService;
    private final AllocationService allocationService;
    private final OutboundOrderRepository outboundOrderRepository;

    public Long allocate(AllocateCommand command) {

        Optional<OutboundOrder> existingOrder = outboundOrderRepository.findByRequestId(command.requestId());

        if (existingOrder.isPresent()) {
            return existingOrderId(existingOrder.get(), command);
        }

        boolean redisReserved = false;
        boolean allocationCommitted = false;

        try {
            redisReserved = redisReservationService.reserve(
                    command.productId(),
                    command.warehouseId(),
                    command.quantity()
            );

            if (!redisReserved) {
                throw new OutOfStockException();
            }

            Long orderId = allocationService.allocate(command);
            allocationCommitted = true;

            return orderId;
        } catch (DataIntegrityViolationException e) {
            // 동시 중복 요청: 다른 요청이 먼저 request_id UNIQUE 제약을 점유한 경우
            return outboundOrderRepository.findByRequestId(command.requestId())
                    .map(order -> existingOrderId(order, command))
                    .orElseThrow(() -> e);
        } finally {
            // DB 할당이 commit 되지 않은 경우에만 Redis 감소를 보상한다.
            if (redisReserved && !allocationCommitted) {
                redisReservationService.release(
                        command.productId(),
                        command.warehouseId(),
                        command.quantity()
                );
            }
        }
    }

    private Long existingOrderId(OutboundOrder order, AllocateCommand command) {
        boolean sameRequest = order.getOrderNo().equals(command.orderNo())
                && order.getProduct().getId().equals(command.productId())
                && order.getWarehouse().getId().equals(command.warehouseId())
                && order.getQuantity() == command.quantity();

        if (!sameRequest) {
            throw new IdempotencyKeyReuseException(command.requestId());
        }

        return order.getId();
    }
}
