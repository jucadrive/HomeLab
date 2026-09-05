import http from 'k6/http';
import { Counter } from 'k6/metrics';

http.setResponseCallback(
    http.expectedStatuses(200, 409)
);

const allocationSuccess =
    new Counter('allocation_success');

const optimisticRetryExhausted =
    new Counter('optimistic_retry_exhausted');

const outOfStock =
    new Counter('out_of_stock');

const unexpectedError =
    new Counter('unexpected_error');

export const options = {
    vus: 100,
    iterations: 1000,

    tags: {
        experiment: 'v1-optimistic-backoff-jitter',
    },

    thresholds: {
        http_req_failed: ['rate==0'],
        unexpected_error: ['count==0'],
    },
};

export default function () {
    const uniqueId =
        `${__VU}-${__ITER}-${Date.now()}`;

    const payload = JSON.stringify({
        orderNo: `ORD-${uniqueId}`,
        requestId: `REQ-${uniqueId}`,
        productId: 4,
        warehouseId: 1,
        quantity: 1,
    });

    const response = http.post(
        'http://localhost:8080/api/allocations',
        payload,
        {
            headers: {
                'Content-Type': 'application/json',
            },
        }
    );

    if (response.status === 200) {
        allocationSuccess.add(1);
        return;
    }

    if (response.status === 409) {
        try {
            const body = response.json();

            if (body.code === 'OPTIMISTIC_RETRY_EXHAUSTED') {
                optimisticRetryExhausted.add(1);
                return;
            }

            if (body.code === 'OUT_OF_STOCK') {
                outOfStock.add(1);
                return;
            }
        } catch (e) {
            // 아래 unexpected_error에서 집계한다.
        }
    }

    unexpectedError.add(1);
}