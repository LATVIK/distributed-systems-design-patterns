import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';

const paymentsCreated = new Counter('payments_created_201');
const paymentsServerErrors = new Counter('payments_errors_5xx');

export const options = {
  vus: 50,
  duration: '60s',
};

export default function () {
  const payload = JSON.stringify({
    merchantId: 'm-1',
    amountMinor: 100,
    currency: 'UAH',
    cardToken: `tok_slow_${__VU}_${__ITER}`,
  });

  const params = {
    headers: {
      'Content-Type': 'application/json',
    },
    timeout: '60s',
  };

  const res = http.post(`${BASE_URL}/api/payments`, payload, params);

  if (res.status === 201) {
    paymentsCreated.add(1);
  } else if (res.status >= 500) {
    paymentsServerErrors.add(1);
  }

  check(res, {
    'status is 201': (r) => r.status === 201,
    'payment status is COMPLETED': (r) => {
      if (r.status !== 201) {
        return false;
      }
      try {
        return r.json('status') === 'COMPLETED';
      } catch (e) {
        return false;
      }
    },
  });
}
