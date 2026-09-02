package com.example.homelab.allocation.api;

import com.example.homelab.allocation.api.dto.AllocateRequest;
import com.example.homelab.allocation.api.dto.AllocateResponse;
import com.example.homelab.allocation.application.AllocateCommand;
import com.example.homelab.allocation.application.RedisAllocationService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/allocations")
@RequiredArgsConstructor
public class AllocationController {

    private final RedisAllocationService allocationService;

    @PostMapping
    public ResponseEntity<AllocateResponse> allocate(@RequestBody AllocateRequest request) {
        Long orderId = allocationService.allocate(
                new AllocateCommand(
                        request.orderNo(),
                        request.requestId(),
                        request.productId(),
                        request.warehouseId(),
                        request.quantity()
                )
        );

        return ResponseEntity.ok(new AllocateResponse(orderId));
    }
}
