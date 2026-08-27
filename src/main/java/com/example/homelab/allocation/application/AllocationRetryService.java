package com.example.homelab.allocation.application;

import com.example.homelab.allocation.exception.OptimisticRetryExhaustedException;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class AllocationRetryService {

    private static final int MAX_ATTEMPTS = 3;

    private final AllocationService allocationService;

    public Long allocate(AllocateCommand command) {
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                return allocationService.allocate(command);
            } catch (OptimisticLockingFailureException e) {
                if (attempt == MAX_ATTEMPTS) {
                    throw new OptimisticRetryExhaustedException(
                            MAX_ATTEMPTS,
                            e
                    );
                }
            }
        }
        throw new IllegalStateException("Unreachable code");
    }
}
