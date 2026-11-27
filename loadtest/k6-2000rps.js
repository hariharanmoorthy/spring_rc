// Holds a constant request rate. Run:
//   k6 run -e RATE=2000 loadtest/k6-2000rps.js
// BASE_URL defaults to http://localhost:8080. Optionally pin an id with -e ID=6.
// If ID is not given, existing employee ids are discovered from the list endpoint.
import http from 'k6/http';
import { check, fail } from 'k6';

const BASE = __ENV.BASE_URL || 'http://localhost:8080';
const API = `${BASE}/api/v1/employees`;
const RATE = parseInt(__ENV.RATE || '2000');

export const options = {
  scenarios: {
    reads: {
      executor: 'constant-arrival-rate',
      rate: RATE,
      timeUnit: '1s',
      duration: '3m',
      preAllocatedVUs: 500,
      maxVUs: 3000,
    },
  },
  thresholds: {
    http_req_failed: ['rate<0.01'],
    http_req_duration: ['p(95)<300'],
    dropped_iterations: ['count<1'],
  },
};

export function setup() {
  if (__ENV.ID) return { ids: [__ENV.ID] };
  const res = http.get(`${API}?page=0&size=50`);
  if (res.status !== 200) fail(`list failed: HTTP ${res.status}`);
  const ids = res.json().map((e) => e.id);
  if (ids.length === 0) fail('no employees found; seed some data first');
  return { ids };
}

export default function (data) {
  // 90% by-id reads, 10% paginated list
  let res;
  if (Math.random() < 0.9) {
    const id = data.ids[Math.floor(Math.random() * data.ids.length)];
    res = http.get(`${API}/${id}`);
  } else {
    res = http.get(`${API}?page=0&size=50`);
  }
  check(res, { 'status 200': (r) => r.status === 200 });
}

