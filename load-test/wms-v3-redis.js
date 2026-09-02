import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';

http.setResponseCallback(
    http.expectedStatuses(200, 409)
);

const successCount = new Counter('allocation_success');
const outOfStockCount = new Counter('out_of_stock');
const unexpectedErrorCount = new Counter('unexpected_error');

export const options = {
    vus: 300,
    iterations: 3000,

    thresholds: {
        http_req_failed: ['rate==0'],
        unexpected_error: ['count==0'],
        allocation_success: ['count==100'],
        out_of_stock: ['count==2900'],
    },
};

export default function () {
    const uniqueId = `${__VU}-${__ITER}`;

    const payload = JSON.stringify({
        orderNo: `ORD-V3-${uniqueId}`,
        requestId: `REQ-V3-${uniqueId}`,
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
            tags: {
                scenario: 'hot-sku-v3-redis',
            },
        }
    );

    if (response.status === 200) {
        successCount.add(1);
        return;
    }

    if (response.status === 409) {
        let body;

        try {
            body = response.json();
        } catch (error) {
            unexpectedErrorCount.add(1);
            return;
        }

        if (body.code === 'OUT_OF_STOCK') {
            outOfStockCount.add(1);
            return;
        }
    }

    check(response, {
        'unexpected response is absent': () => false,
    });

    unexpectedErrorCount.add(1);
}
