# 🚆 RailFlow — Distributed Railway Reservation Platform

RailFlow is a railway reservation platform built as Spring Boot microservices with a React passenger app. It handles **thousands of passengers competing for the same seats**: no seat is ever sold twice, abandoned holds release themselves, full trains fall back to **RAC and a waitlist that upgrades itself**, and payments, confirmations, cancellations and refunds stay consistent across services without distributed transactions.

```
Java 21 · Spring Boot 3.3 · Spring Cloud Gateway · PostgreSQL 16 · Redis 7 · Kafka 3.8 · React 18 + Vite + TypeScript
OpenTelemetry · Jaeger · Prometheus · Grafana · Docker · Kubernetes (Kustomize) · AWS (EKS, RDS, ElastiCache, MSK) · Terraform
```

| What it proves | How |
|---|---|
| **No double booking under contention** | Atomic Redis Lua seat holds + PostgreSQL `EXCLUDE` constraint, verified by a 50-thread Testcontainers test |
| **Segment-aware inventory** | A seat sold Delhi→Kota can be resold Kota→Mumbai (per-route-leg locking, range-overlap constraint) |
| **Automatic hold expiry** | Redis TTL frees seats; a `SKIP LOCKED` sweeper expires bookings and voids payments |
| **Exactly-once effects over at-least-once Kafka** | Transactional outbox + idempotent consumers |
| **Saga with compensation** | Paid but seats lost → `BOOKING_FAILED` → automatic full refund |
| **Real-time availability** | Server-Sent Events fanned out across replicas via Redis Pub/Sub |
| **RAC & waitlist with auto-promotion** | FIFO queue per run/class; a cancellation promotes RAC → confirmed and WL → RAC in one serialised transaction; charting refunds whoever is still waitlisted |
| **Payment security** | HMAC-verified checkout callbacks and webhooks (Razorpay adapter + sandbox); partial refunds accumulate and are capped |
| **Zero-trust auth** | RS256 tokens signed only by auth-service, verified everywhere via JWKS; brute-force lockout; append-only audit log |
| **One trace per request, across Kafka** | OpenTelemetry context is persisted in the outbox row and restored by the relay, so gateway → booking → Kafka → payment/notification/analytics is one trace |
| **Real Indian Railways data, on a tiny quota** | Every real train in search with class status and fares, real timetables and coach rakes on booking, live running status, station boards, train info, fare comparison and PNR from the RailCore API — behind a two-age cache, single-flight, a Redis-wide request budget (month, day and minute) and a circuit breaker, so a 500-requests/month plan serves the whole product |
| **Production operations** | Probes, HPA, PDB, NetworkPolicy, rate limiting, circuit breakers, Grafana dashboard, 13 Prometheus alerts |

| Passenger app: live seat map over SSE | Ticket with waitlist status |
|---|---|
| ![Seat selection with live availability](docs/web-seatmap.png) | ![A waitlisted ticket showing booking vs current status](docs/web-ticket-waitlist.png) |
| **One booking = one trace across 5 services (Jaeger)** | **Grafana overview (RED + business + security)** |
| ![Jaeger trace spanning the gateway, booking, Kafka relay, payment, notification and analytics](docs/jaeger-trace.png) | ![Grafana dashboard](docs/grafana-overview.png) |

| **Real trains in search, with Indian Railways class status (RailCore)** | **Live running status of a real train** |
|---|---|
| ![Search showing a real Indian Railways train with per-class status and fares](docs/web-real-search.png) | ![Live running status with progress, delay and per-station times](docs/web-live-status.png) |
| **Train info: timetable and coach position** | **Sign in** |
| ![Train timetable, running days and the coach order from the engine](docs/web-train-info.png) | ![Sign-in page](docs/web-login.png) |

![Admin dashboard: KPIs, revenue trends, bookings, train operations and the live SSE seat map](docs/dashboard.png)

---

## Architecture

```mermaid
flowchart LR
    U[Passenger web app<br/>React · nginx] -->|/api, SSE| GW[API Gateway<br/>JWT/JWKS · rate limit · circuit breaker]
    A[Admin Dashboard] --> GW
    GW --> AUTH[auth-service]
    GW --> TRAIN[train-service]
    GW --> BOOK[booking-service]
    GW --> PAY[payment-service]
    GW --> NOTIF[notification-service]
    GW --> ANA[analytics-service]

    BOOK -- journey + fare<br/>REST, circuit breaker --> TRAIN
    BOOK <-->|seat holds · Lua · TTL<br/>Pub/Sub availability| R[(Redis)]
    TRAIN <-->|search cache| R
    GW <-->|token buckets| R
    GW -. JWKS .-> AUTH
    BOOK -. JWKS .-> AUTH
    PAY <-->|orders · refunds| PG[[Razorpay]]

    TRAIN -- train.events --> K{{Kafka}}
    BOOK -- booking.events --> K
    PAY -- payment.events --> K
    K --> BOOK & PAY & NOTIF & ANA

    AUTH --- D1[(auth DB)]
    TRAIN --- D2[(train DB)]
    BOOK --- D3[(booking DB)]
    PAY --- D4[(payment DB)]
    NOTIF --- D5[(notification DB)]
    ANA --- D6[(analytics DB)]
```

| Service | Port | Responsibility |
|---|---|---|
| `api-gateway` | 8080 | Edge JWT validation, header anti-spoofing, Redis token-bucket rate limiting (per user/IP), Resilience4j circuit breakers, CORS, request IDs |
| `auth-service` | 8081 | Registration, login, **RS256 access tokens + JWKS endpoint**, rotating refresh tokens with reuse detection, **brute-force lockout, append-only audit log**, admin user management |
| `train-service` | 8082 | Stations, trains, coaches, routes, dated runs, search with day-rollover handling, fares, **real-time run status** → `train.events` |
| `booking-service` | 8083 | Seat allocation, **Redis seat locks**, bookings, **RAC/waitlist queue, auto-promotion and charting**, cancellations/refund policy, expiry sweeper, payment saga, **SSE live seat map** |
| `payment-service` | 8084 | Payment intents, provider orders, signature verification, webhooks, full and partial refunds (Razorpay or sandbox) |
| `notification-service` | 8085 | Email (SMTP) + in-app inbox for every booking/payment/delay event |
| `analytics-service` | 8086 | CQRS read model of bookings/payments; admin KPIs, revenue trends, routes, trains |
| `web-app` | 3001 | Passenger app (React + Vite + TS): search, live seat picker, RAC/WL booking, checkout with hold countdown, trips, PNR status, inbox |
| `admin-dashboard` | 3000 | Static admin UI: KPIs, charts, bookings, train operations, live seat map |

There's a deeper write-up, with sequence diagrams, failure modes and scaling notes, in **[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)**. Interview talking points are in **[docs/INTERVIEW_GUIDE.md](docs/INTERVIEW_GUIDE.md)**.

---

## The booking flow (saga)

```mermaid
sequenceDiagram
    autonumber
    participant C as Client
    participant B as booking-service
    participant R as Redis
    participant DB as booking DB
    participant K as Kafka
    participant P as payment-service

    C->>B: POST /api/bookings (Idempotency-Key)
    B->>R: Lua: lock seat-legs all-or-nothing, TTL 10m
    B->>DB: TX{ booking PENDING_PAYMENT + outbox BOOKING_CREATED }
    B-->>C: 201 PNR, seats, holdExpiresAt
    DB--)K: outbox relay → BOOKING_CREATED
    K--)P: create payment intent
    C->>P: initiate → provider order → checkout → verify(HMAC)
    P--)K: PAYMENT_SUCCEEDED (outbox)
    K--)B: confirm
    B->>R: re-assert hold (re-entrant)
    B->>DB: TX{ INSERT seat_allocations (EXCLUDE constraint) + CONFIRMED + outbox }
    alt seats lost (hold expired & taken)
        B--)K: BOOKING_FAILED
        K--)P: compensating full refund
    end
    K--)C: email / inbox (notification-service)
```

---

## Quick start

Prerequisites: Java 21, Maven 3.9+, Docker. `jq` is needed for the smoke test.

```bash
make up          # dev signing key → mvn package → images → postgres, redis, kafka, mailpit, jaeger, 7 services, 2 UIs
make smoke       # end-to-end: book → pay → confirm → cancel → refund → JWKS & forged-token check → lockout & audit
                 #             → fill a small train → RAC → WL → cancellation promotes RAC→CNF and WL→RAC
```

| URL | What |
|---|---|
| http://localhost:3001 | **Passenger web app** |
| http://localhost:3000 | Admin dashboard (`admin@railflow.dev` / `Admin@12345`) |
| http://localhost:8080 | API gateway (all `/api/**`, `/.well-known/jwks.json`) |
| http://localhost:16686 | Jaeger: distributed traces |
| http://localhost:8025 | Mailpit: every email the platform sends |
| http://localhost:808{1..6}/swagger-ui.html | OpenAPI per service (inside the compose network) |

`docker compose --profile observability up -d` adds Prometheus with the alert rules (:9090) and Grafana with the provisioned RailFlow dashboard (:3002).

Web app development: `cd web-app && npm install && npm run dev` (Vite on :5173, proxies `/api` to the gateway).

### Real Indian Railways data (optional)

RailFlow works on its own demo network. With a [RailCore](https://railcore.tech/developers) API key (Indian Railways developer API, `https://ir.railcore.tech/v1`) it also uses real data:

```bash
echo 'RAILCORE_API_KEY=your-key' >> .env     # .env is git-ignored; never commit the key
make up
```

Create the key at railcore.tech (Dashboard → Developer → API keys). It is read only by train-service and sent as the `X-RailCore-Key` header; it never reaches the browser.

| Feature (web page) | RailCore endpoint | Plan |
|---|---|---|
| Real trains in search, with Indian Railways' class status and fare (`/`) | `/routes/trains` | all |
| Book any real train: its timetable and real coach rake are imported once (`POST /api/trains/open-run`) | `/trains/{n}/schedule`, `/trains/{n}/coach-position` | all |
| Station autocomplete beyond the demo stations (looked up once per query, then stored) | `/stations/search` | all |
| Live running status: position, delay, speed, ETA at every station (`/live/:train`) | `/trains/{n}/live` | all |
| Station board: arrivals, departures, platforms (`/board/:station`) | `/stations/{code}/live` | all |
| Train info: timetable, running days, classes, coach position (`/trains/:train`) | `/trains/search`, `/trains/{n}`, `…/schedule`, `…/coach-position` | all |
| Fares: compare every train on a route, unreserved (UTS) fare (`/fares`) | `/fares/search`, `/fares/estimate`, `/fares/unreserved` | all |
| Live seat availability and the 14-day calendar (`/fares` → Seat availability) | `/availability/seats`, `/availability/calendar`, `/availability/classes` | Starter+ |
| Indian Railways PNR status with confirmation chance (`/pnr`) | `/pnr/{pnr}` | Starter+ |
| Chart status and post-chart vacant berths (API only) | `/charts/status`, `/charts/vacant-berths` | Scale+ |

Endpoints outside your plan answer *plan upgrade required*; RailFlow shows that plainly and does not ask again for 6 hours. Real delays read from live status update the RailFlow run and notify booked passengers.

The free plan allows 500 requests a month, 100 a day and 60 a minute, so every upstream call is cached (timetables 7 days, route searches 6 hours, live status and boards 2 minutes; stale copies are served on errors) and capped by a cluster-wide budget: `RAILCORE_MONTHLY_BUDGET` (default 450), `RAILCORE_DAILY_BUDGET` (90) and `RAILCORE_PER_MINUTE_BUDGET` (50). Raise them on a paid plan. Admins can see usage at `GET /api/rail/status`. Seats on real trains are sold by RailFlow with sandbox payments: no real IRCTC ticket is issued. Data from RailCore, which is independent of IRCTC and Indian Railways.

### Run the tests

```bash
mvn verify       # unit tests + Testcontainers integration tests (real PostgreSQL & Redis)
```

The key test is `booking-service/.../ConcurrentBookingIntegrationTest`:

- 50 threads book **the same seat** at once → exactly **1** succeeds.
- 48 threads × 2 seats race for one coach (56 confirmed berths + 8 RAC berths) → **no duplicate seat**, never more than 56 sold, none from the RAC quota, and the coach still fills (≥ 52).
- NDLS→KOTA and KOTA→BCT share one physical seat. Overlapping segments don't.
- The same `Idempotency-Key` returns the same booking. Duplicate payment events are ignored.
- A raw SQL insert of an overlapping allocation is rejected by the `EXCLUDE` constraint.
- A full coach goes CNF → RAC → WL; one cancellation promotes RAC 1 to the freed berth and WL 1 to the freed half-berth.

`auth-service/.../AuthSecurityIntegrationTest` verifies tokens against the live JWKS, fires 8 parallel wrong passwords (exactly one `ACCOUNT_LOCKED`, the right password then gets `423`) and proves the audit table rejects `DELETE`. `common/.../JwtTokenProviderTest` covers key rotation, rate-limited JWKS refetching and the RS256→HS256 algorithm-confusion attack.

### Load test

```bash
k6 run -e GW=http://localhost:8080 -e DATE=$(date -d '+3 days' +%F) load-tests/booking-rush.js
```

This ramps to 200 bookings per second on one train and asserts p95 < 800 ms, no 5xx, and **never oversold**.

Measured result (whole stack in Docker Compose on one 4-vCPU, 16 GB machine, 100 test users): 16,299 booking requests in 100 s, peaking at 200 per second on one train. Hold latency p50 2.8 ms, p95 6.5 ms, p99 27 ms, 0 errors. All 184 AC3 berths were confirmed exactly once; the next 119 passengers were queued as 16 RAC and 103 waitlist, and every later request got a clean sold-out `409`.

---

## API tour

```bash
GW=http://localhost:8080
# auth
curl -X POST $GW/api/auth/register -H 'Content-Type: application/json' \
  -d '{"email":"asha@example.com","password":"Passw0rd1","fullName":"Asha"}'
TOKEN=$(curl -s -X POST $GW/api/auth/login -H 'Content-Type: application/json' \
  -d '{"email":"asha@example.com","password":"Passw0rd1"}' | jq -r .accessToken)

# search & availability (public)
curl "$GW/api/trains/search?from=NDLS&to=BCT&date=2026-12-20"
curl "$GW/api/availability/runs/1?from=KOTA&to=BRC&seatMap=true"
curl -N "$GW/api/availability/runs/1/stream?from=NDLS&to=BCT"        # live SSE

# hold seats (auto-allocated, or pass "seats":["B1-11","B1-12"]); "allowWaitlist":true books RAC/WL when full
curl -X POST $GW/api/bookings -H "Authorization: Bearer $TOKEN" -H "Idempotency-Key: $(uuidgen)" \
  -H 'Content-Type: application/json' -d '{"trainRunId":1,"fromStation":"NDLS","toStation":"BCT",
  "coachType":"AC3","passengers":[{"name":"Asha","age":31,"gender":"F"}]}'

# pay: real flow = initiate → provider checkout → verify; sandbox shortcut:
curl -X POST $GW/api/payments/{bookingId}/simulate -H "Authorization: Bearer $TOKEN"

curl $GW/api/bookings/{bookingId} -H "Authorization: Bearer $TOKEN"          # CONFIRMED
curl -X POST $GW/api/bookings/{bookingId}/cancel -H "Authorization: Bearer $TOKEN"
curl $GW/api/notifications -H "Authorization: Bearer $TOKEN"
```

| Area | Endpoints |
|---|---|
| Auth | `POST /api/auth/{register,login,refresh,logout}` · `GET /api/auth/me` · `GET /.well-known/jwks.json` · admin: `GET /api/auth/admin/users`, `POST …/users/{id}/{disable,unlock}`, `GET /api/auth/admin/audit?email&userId&event` |
| Trains | `GET /api/trains/search` · `GET /api/trains/runs/{id}` · `GET /api/trains/{no}/runs/{date}` · `GET /api/stations?q=` · admin: `POST /api/trains`, `POST /api/trains/{id}/runs`, `PATCH /api/trains/runs/{id}/status` |
| Availability | `GET /api/availability/runs/{id}?from&to&seatMap` · `GET …/stream` (SSE) |
| Bookings | `POST /api/bookings` · `GET /api/bookings` · `GET /api/bookings/{id}` · `GET /api/bookings/pnr/{pnr}` · `POST /api/bookings/{id}/cancel` · admin: `GET /api/admin/bookings` |
| Payments | `POST /api/payments/{bookingId}/initiate` · `POST /api/payments/verify` · `POST /api/payments/webhook` · `GET /api/payments/{bookingId}` · admin: `GET /api/admin/payments` |
| Notifications | `GET /api/notifications` · `GET /api/notifications/unread-count` · `POST /api/notifications/{id}/read` |
| Analytics (admin) | `GET /api/admin/analytics/{summary,daily,top-routes,trains,classes}?days=` |

Availability per class reports `status` as the next passenger would get it: `AVAILABLE-n`, `RAC-n`, `WL-n` or `REGRET`. Each passenger carries `bookingStatus` (at booking, e.g. `WL/7`) and `currentStatus` (now, e.g. `RAC 2 (B3-7A)` or `CNF B3-12`).

Errors share one shape everywhere: `{timestamp, status, code, message, path, fieldErrors}`, for example `409 SEAT_UNAVAILABLE`, `409 REGRET`, `423 ACCOUNT_LOCKED`, `429 TOO_MANY_HOLDS` or `503 TRAIN_SERVICE_UNAVAILABLE`.

---

## Deploying

**Kubernetes (kind/minikube).** Run `make build && docker compose build`, load the images into the cluster, then `make k8s-local` (it generates the auth-service signing key into a Secret that only auth-service mounts). Clusters with kube-prometheus-stack can add the `infra/k8s/components/monitoring` component: ServiceMonitor, PrometheusRule (generated from `infra/docker/alerts.yml` by `scripts/gen-prometheus-rule.py`) and the Grafana dashboard.

**AWS.** `infra/terraform` provisions a 3-AZ VPC, EKS, Multi-AZ RDS PostgreSQL, ElastiCache Redis with failover, a 3-broker MSK cluster, ECR repositories, Secrets Manager entries and the RS256 signing key (`tls_private_key`, in its own secret). `infra/k8s/overlays/aws` swaps in the managed endpoints, the ALB ingress (1 h idle timeout for SSE) and External Secrets. `.github/workflows/ci.yml` runs build + Testcontainers tests, then pushes images per commit (GitHub OIDC → ECR) and does an approval-gated rollout.

```bash
cd infra/terraform && terraform init && terraform apply
$(terraform output -raw kubeconfig_command)
# fill the REPLACE_WITH_* endpoints in infra/k8s/overlays/aws/kustomization.yaml from `terraform output`
kubectl apply -k ../k8s/overlays/aws
```

---

## Repository layout

```
common/                 shared events, JWT, error model, transactional outbox, idempotent consumer (auto-configured)
api-gateway/            Spring Cloud Gateway (reactive)
auth-service/  train-service/  booking-service/  payment-service/  notification-service/  analytics-service/
web-app/                passenger app (React + Vite + TypeScript, served by nginx)
admin-dashboard/        static admin UI (no build step)
infra/docker/           compose support files, Prometheus alerts, Grafana provisioning + dashboard
infra/k8s/              Kustomize base + local/aws overlays + optional monitoring component
infra/terraform/        AWS infrastructure          load-tests/  k6      scripts/  e2e smoke test
docs/                   ARCHITECTURE.md, INTERVIEW_GUIDE.md
```
