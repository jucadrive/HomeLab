import http from 'k6/http';
import { Counter } from 'k6/metrics';

http.setResponseCallback(
    http.expectedStatuses(200, 409)
);

const successCount =
    new Counter('allocation_success');

const outOfStockCount =
    new Counter('out_of_stock');

const pessimisticLockFailureCount =
    new Counter('pessimistic_lock_failure');

const unexpectedErrorCount =
    new Counter('unexpected_error');

export const options = {
    vus: 100,
    iterations: 1000,
};

export default function () {

    const uniqueId = `${__VU}-${__ITER}-${Date.now()}`;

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
        successCount.add(1);
        return;
    }

    if (response.status === 409) {
        try {
            const body = response.json();

            if (body.code === 'OUT_OF_STOCK') {
                outOfStockCount.add(1);
                return;
            }

            if (body.code === 'PESSIMISTIC_LOCK_FAILURE') {
                pessimisticLockFailureCount.add(1);
                return;
            }

        } catch (e) {
            // unexpected 처리
        }
    }

    unexpectedErrorCount.add(1);
}