import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';

http.setResponseCallback(http.expectedStatuses(200));

const idempotentSuccess = new Counter('idempotent_success');
const orderIdMismatch = new Counter('order_id_mismatch');
const unexpectedError = new Counter('unexpected_error');

const baseUrl = __ENV.BASE_URL || 'http://localhost:8080';
const orderNo = __ENV.ORDER_NO || 'ORD-V5-IDEMPOTENCY-001';
const requestId = __ENV.REQUEST_ID || 'REQ-V5-IDEMPOTENCY-001';

const payload = JSON.stringify({
    orderNo,
    requestId,
    productId: 4,
    warehouseId: 1,
    quantity: 1,
});

// k6는 VU마다 독립 JavaScript runtime을 사용한다.
// 같은 VU가 받은 반복 응답의 orderId가 바뀌는지도 추가로 검증한다.
let orderIdForVu;

export const options = {
    vus: 10,
    iterations: 100,

    thresholds: {
        http_req_failed: ['rate==0'],
        idempotent_success: ['count==100'],
        order_id_mismatch: ['count==0'],
        unexpected_error: ['count==0'],
    },
};

export default function () {
    const response = http.post(
        `${baseUrl}/api/allocations`,
        payload,
        {
            headers: {
                'Content-Type': 'application/json',
            },
            tags: {
                scenario: 'v5-idempotency-same-request',
            },
        }
    );

    let body;

    try {
        body = response.json();
    } catch (error) {
        unexpectedError.add(1);
        check(response, {
            'response body is valid JSON': () => false,
        });
        return;
    }

    const isValid = check(response, {
        'response status is 200': (res) => res.status === 200,
        'response has orderId': () => body.orderId !== null && body.orderId !== undefined,
    });

    if (!isValid) {
        unexpectedError.add(1);
        return;
    }

    if (orderIdForVu === undefined) {
        orderIdForVu = body.orderId;
    } else if (orderIdForVu !== body.orderId) {
        orderIdMismatch.add(1);
    }

    idempotentSuccess.add(1);
}
