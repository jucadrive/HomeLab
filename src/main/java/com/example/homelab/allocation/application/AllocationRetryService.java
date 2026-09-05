package com.example.homelab.allocation.application;

import com.example.homelab.allocation.exception.OptimisticRetryExhaustedException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;

import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

@Service
public class AllocationRetryService {

    /*
     * 기존 optimistic retry와 비교하기 위해
     * 최대 시도 횟수는 기존과 동일하게 유지한다.
     *
     * 최초 요청 1회 + 재시도 최대 2회
     */
    private static final int MAX_ATTEMPTS = 3;

    /*
     * 첫 번째 충돌 후 최대 5ms
     * 두 번째 충돌 후 최대 10ms
     *
     * MAX_ATTEMPTS가 늘어나더라도 최대 50ms를 넘지 않는다.
     */

    private static final long BASE_DELAY_MS = 5L;
    private static final long MAX_DELAY_MS = 50L;

    private final AllocationService allocationService;

    private final Counter conflictCounter;
    private final Counter retryScheduledCounter;
    private final Counter retryExhaustedCounter;
    private final DistributionSummary backoffDelaySummary;

    public AllocationRetryService(
            AllocationService allocationService,
            MeterRegistry meterRegistry
    ) {
        this.allocationService = allocationService;

        this.conflictCounter = Counter.builder("wms.allocation.optimistic.conflicts")
                .description("Optimistic lock conflict count")
                .register(meterRegistry);

        this.retryScheduledCounter = Counter.builder("wms.allocation.optimistic.retries.scheduled")
                .description("Optimistic lock retry scheduled count")
                .register(meterRegistry);

        this.retryExhaustedCounter = Counter.builder("wms.allocation.optimistic.retries.exhausted")
                .description("Optimistic lock retry exhausted count")
                .register(meterRegistry);

        this.backoffDelaySummary = DistributionSummary.builder("wms.allocation.optimistic.backoff.delay")
                .description("Selected optimistic retry backoff delay")
                .baseUnit("milliseconds")
                .register(meterRegistry);
    }


    public Long allocate(AllocateCommand command) {
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                /*
                 * AllocationService와 @Transactional 메서드를
                 * 매번 다시 호출하므로 각 재시도는 새로운 트랜잭션이다.
                 */
                return allocationService.allocate(command);
            } catch (OptimisticLockingFailureException e) {
                conflictCounter.increment();

                if (attempt == MAX_ATTEMPTS) {
                    retryExhaustedCounter.increment();

                    throw new OptimisticRetryExhaustedException(MAX_ATTEMPTS, e);
                }

                long delayMs = calculateFullJitterDelay(attempt);

                retryScheduledCounter.increment();
                backoffDelaySummary.record(delayMs);

                sleep(delayMs);
            }
        }
        throw new IllegalStateException("Unreachable code");
    }

    /*
     * Full Jitter:
     *
     * delay = random(0, min(maxDelay, baseDelay * 2^(attempt - 1)))
     *
     * 첫 번째 충돌: 0~5ms
     * 두 번째 충돌: 0~10ms
     */
    private long calculateFullJitterDelay(int failedAttempt) {
        long exponentialDelay = BASE_DELAY_MS * (1L << (failedAttempt - 1));

        long upperBoundMs = Math.min(exponentialDelay, MAX_DELAY_MS);

        return ThreadLocalRandom.current().nextLong(upperBoundMs + 1);
    }

    private void sleep(long delayMs) {
        if (delayMs == 0L) {
            return;
        }

        try {
            TimeUnit.MILLISECONDS.sleep(delayMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();

            throw new IllegalStateException(
                    "Optimistic retry backoff was interrupted",
                    e
            );
        }
    }
}
