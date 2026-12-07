// k6 load test: a "Tatkal-style" rush where many users try to book the same train at the same moment.
//   k6 run -e GW=http://localhost:8080 -e DATE=2026-12-20 load-tests/booking-rush.js
// Asserts: p95 latency under 800ms for holds, no 5xx, and never more seats sold than exist (checked in teardown).
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter } from 'k6/metrics';
import { uuidv4 } from 'https://jslib.k6.io/k6-utils/1.4.0/index.js';

const GW = __ENV.GW || 'http://localhost:8080';
const DATE = __ENV.DATE;
const held = new Counter('seats_held');
const rejected = new Counter('holds_rejected_409');

export const options = {
  scenarios: {
    rush: { executor: 'ramping-arrival-rate', startRate: 20, timeUnit: '1s', preAllocatedVUs: 200,
      stages: [{ target: 200, duration: '30s' }, { target: 200, duration: '60s' }, { target: 0, duration: '10s' }] },
  },
  thresholds: {
    'http_req_duration{name:hold}': ['p(95)<800'],
    'http_req_failed{name:hold}': ['rate<0.5'],     // 409s for sold-out are expected; 5xx are not
    checks: ['rate>0.99'],
  },
};

const json = { headers: { 'Content-Type': 'application/json' } };

export function setup() {
  const run = http.get(`${GW}/api/trains/search?from=NDLS&to=BCT&date=${DATE}`).json()[0].runId;
  const tokens = [];
  for (let i = 0; i < 50; i++) {      // pool of users (the gateway rate-limits per user)
    const email = `load-${uuidv4()}@example.com`;
    const r = http.post(`${GW}/api/auth/register`, JSON.stringify({ email, password: 'Passw0rd1', fullName: 'Load' }), json);
    tokens.push(r.json('accessToken'));
  }
  return { run, tokens };
}

export default function ({ run, tokens }) {
  const token = tokens[Math.floor(Math.random() * tokens.length)];
  const res = http.post(`${GW}/api/bookings`, JSON.stringify({
    trainRunId: run, fromStation: 'NDLS', toStation: 'BCT', coachType: 'AC3',
    passengers: [{ name: 'A', age: 30, gender: 'M' }],
  }), { headers: { ...json.headers, Authorization: `Bearer ${token}`, 'Idempotency-Key': uuidv4() }, tags: { name: 'hold' } });
  check(res, { 'no server error': (r) => r.status < 500 });
  if (res.status === 201) held.add(1);
  if (res.status === 409 || res.status === 429) rejected.add(1);
  sleep(0.1);
}

export function teardown({ run }) {
  const a = http.get(`${GW}/api/availability/runs/${run}?from=NDLS&to=BCT`).json();
  const ac3 = a.classes.find((c) => c.coachType === 'AC3');
  check(ac3, { 'never oversold': (c) => c.held + c.booked <= c.totalSeats && c.available >= 0 });
  console.log(`AC3: total=${ac3.totalSeats} held=${ac3.held} booked=${ac3.booked} available=${ac3.available}`);
}
