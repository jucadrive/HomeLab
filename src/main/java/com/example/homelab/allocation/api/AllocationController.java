package com.example.homelab.allocation.api;

import com.example.homelab.allocation.api.dto.AllocateRequest;
import com.example.homelab.allocation.api.dto.AllocateResponse;
import com.example.homelab.allocation.application.AllocateCommand;
import com.example.homelab.allocation.application.AllocationRetryService;
import com.example.homelab.allocation.application.AllocationService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/allocations")
@RequiredArgsConstructor
public class AllocationController {

    private final AllocationService allocationService;
    private final AllocationRetryService allocationRetryService;

    @PostMapping
    public AllocateResponse allocate(@RequestBody AllocateRequest request) {
        Long orderId = allocationRetryService.allocate(
                new AllocateCommand(
                        request.orderNo(),
                        request.requestId(),
                        request.productId(),
                        request.warehouseId(),
                        request.quantity()
                )
        );

        return new AllocateResponse(orderId);
    }
}
