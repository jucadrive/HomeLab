import http from 'k6/http';
import { check } from 'k6';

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

    const params = {
        headers: {
            'Content-Type': 'application/json',
        },
    };

    const response = http.post(
        'http://localhost:8080/api/allocations',
        payload,
        params
    );

    check(response, {
        'status is 200': (r) => r.status === 200,
    });
}