// Run: k6 run loadtest/k6-employees.js   (BASE_URL defaults to http://localhost:8080)
import http from 'k6/http';
import { check, sleep } from 'k6';

const BASE = __ENV.BASE_URL || 'http://localhost:8080';
const API = `${BASE}/api/v1/employees`;

export const options = {
  stages: [
    { duration: '30s', target: 50 },
    { duration: '1m', target: 200 },
    { duration: '1m', target: 500 },
    { duration: '30s', target: 0 },
  ],
  thresholds: {
    http_req_failed: ['rate<0.01'],
    http_req_duration: ['p(95)<500'],
  },
};

export default function () {
  const list = http.get(`${API}?page=0&size=50`);
  check(list, { 'list 200': (r) => r.status === 200 });

  const created = http.post(
    API,
    JSON.stringify({ name: `load-${__VU}-${__ITER}`, salary: 1000 }),
    { headers: { 'Content-Type': 'application/json' } }
  );
  check(created, { 'create 201': (r) => r.status === 201 });

  if (created.status === 201) {
    const id = created.json('id');
    check(http.get(`${API}/${id}`), { 'get 200': (r) => r.status === 200 });
    http.del(`${API}/${id}`);
  }
  sleep(0.1);
}

