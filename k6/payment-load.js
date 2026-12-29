import http from 'k6/http';
import { check } from 'k6';

const BASE_URL = __ENV.TARGET_URL || 'http://127.0.0.1:8080';

// Synthetic dev-seeded merchant API keys (created only when SWITCH_SEED_ENABLED=true)
const MERCHANT_KEYS = [
  __ENV.MERCHANT_ALPHA_KEY || 'sk_synth_merchant_alpha_local_dev',
  __ENV.MERCHANT_BETA_KEY || 'sk_synth_merchant_beta_local_dev',
];

const CURRENCIES = ['KES', 'USD', 'EUR'];

export const options = {
  scenarios: {
    sustained_payment_intake: {
      executor: 'constant-arrival-rate',
      rate: Number(__ENV.TARGET_RPS || 100),
      timeUnit: '1s',
      duration: __ENV.DURATION || '30s',
      preAllocatedVUs: 20,
      maxVUs: 60,
    },
  },
  thresholds: {
    http_req_failed: ['rate<0.01'],
    http_req_duration: ['p(95)<150'],
    checks: ['rate>0.99'],
  },
};

export default function () {
  const iter = __ITER;
  const vu = __VU;
  const key = MERCHANT_KEYS[(vu + iter) % MERCHANT_KEYS.length];
  const currency = CURRENCIES[(vu + iter) % CURRENCIES.length];
  const idemKey = `k6-${__ENV.RUN_ID || 'run'}-${vu}-${iter}`;

  const payload = JSON.stringify({
    amountMinor: 10000 + ((iter % 50) * 100),
    currency: currency,
    beneficiaryCode: 'SYNTH-BANK-01',
    beneficiaryAccount: 'SYNTH-ACCT-0042',
    reference: `K6-REF-${vu}-${iter}`,
  });

  const params = {
    headers: {
      'Content-Type': 'application/json',
      'X-API-Key': key,
      'Idempotency-Key': idemKey,
      'X-Request-ID': `req-${idemKey}`,
    },
    tags: { endpoint: 'submit_payment' },
  };

  const res = http.post(`${BASE_URL}/v1/payments`, payload, params);

  check(res, {
    'status is 202': (r) => r.status === 202,
    'transfer accepted': (r) => {
      try {
        const body = r.json();
        return body && body.status === 'ACCEPTED' && Boolean(body.transferId);
      } catch (e) {
        return false;
      }
    },
  });
}
