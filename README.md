# 🚆 RailFlow — Distributed Railway Reservation Platform

RailFlow is a railway booking backend built as Spring Boot microservices. It handles **thousands of passengers competing for the same seats**: no seat is ever sold twice, abandoned holds release themselves, and payments, confirmations, cancellations and refunds stay consistent across services without distributed transactions.

```
Java 21 · Spring Boot 3.3 · Spring Cloud Gateway · PostgreSQL 16 · Redis 7 · Kafka 3.8
Docker · Kubernetes (Kustomize) · AWS (EKS, RDS, ElastiCache, MSK) via Terraform · GitHub Actions
```

| What it proves | How |
|---|---|
| **No double booking under contention** | Atomic Redis Lua seat holds + PostgreSQL `EXCLUDE` constraint, verified by a 50-thread Testcontainers test |
| **Segment-aware inventory** | A seat sold Delhi→Kota can be resold Kota→Mumbai (per-route-leg locking, range-overlap constraint) |
| **Automatic hold expiry** | Redis TTL frees seats; a `SKIP LOCKED` sweeper expires bookings and voids payments |
| **Exactly-once effects over at-least-once Kafka** | Transactional outbox + idempotent consumers |
| **Saga with compensation** | Paid but seats lost → `BOOKING_FAILED` → automatic full refund |
| **Real-time availability** | Server-Sent Events fanned out across replicas via Redis Pub/Sub |
| **Payment security** | HMAC-verified checkout callbacks and webhooks (Razorpay adapter + sandbox) |
| **Production operations** | Probes, HPA, PDB, NetworkPolicy, rate limiting, circuit breakers, Prometheus metrics |

![Admin dashboard: KPIs, revenue trends, bookings, train operations and the live SSE seat map](docs/dashboard.png)

---

## Architecture

```mermaid
flowchart LR
    U[Web / Mobile] -->|HTTPS| GW[API Gateway<br/>JWT · rate limit · circuit breaker]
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
| `auth-service` | 8081 | Registration, login, JWT access tokens, **rotating refresh tokens with reuse detection**, admin user management |
| `train-service` | 8082 | Stations, trains, coaches, routes, dated runs, search with day-rollover handling, fares, **real-time run status** → `train.events` |
| `booking-service` | 8083 | Seat allocation, **Redis seat locks**, bookings, cancellations/refund policy, expiry sweeper, payment saga, **SSE live seat map** |
| `payment-service` | 8084 | Payment intents, provider orders, signature verification, webhooks, refunds (Razorpay or sandbox) |
| `notification-service` | 8085 | Email (SMTP) + in-app inbox for every booking/payment/delay event |
| `analytics-service` | 8086 | CQRS read model of bookings/payments; admin KPIs, revenue trends, routes, trains |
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
make up          # mvn package → docker images → postgres, redis, kafka, mailpit, 7 services, dashboard
make smoke       # end-to-end: register → search → hold → pay → CONFIRMED → cancel → refund → emails → analytics
```

| URL | What |
|---|---|
| http://localhost:8080 | API gateway (all `/api/**`) |
| http://localhost:3000 | Admin dashboard (`admin@railflow.dev` / `Admin@12345`) |
| http://localhost:8025 | Mailpit: every email the platform sends |
| http://localhost:808{1..6}/swagger-ui.html | OpenAPI per service (inside the compose network) |

Optional: `docker compose --profile observability up -d` adds Prometheus (:9090) and Grafana (:3001).

### Run the tests

```bash
mvn verify       # unit tests + Testcontainers integration tests (real PostgreSQL & Redis)
```

The key test is `booking-service/.../ConcurrentBookingIntegrationTest`:

- 50 threads book **the same seat** at once → exactly **1** succeeds.
- 48 threads × 2 seats race for a 64-seat coach → **no duplicate seat**, at most 64 sold, and the coach still fills (≥ 60).
- NDLS→KOTA and KOTA→BCT share one physical seat. Overlapping segments don't.
- The same `Idempotency-Key` returns the same booking. Duplicate payment events are ignored.
- A raw SQL insert of an overlapping allocation is rejected by the `EXCLUDE` constraint.

### Load test

```bash
k6 run -e GW=http://localhost:8080 -e DATE=$(date -d '+3 days' +%F) load-tests/booking-rush.js
```

This ramps to 200 bookings per second on one train and asserts p95 < 800 ms, no 5xx, and **never oversold**.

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

# hold seats (auto-allocated, or pass "seats":["B1-11","B1-12"])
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
| Auth | `POST /api/auth/{register,login,refresh,logout}` · `GET /api/auth/me` · admin: `GET /api/auth/admin/users`, `POST …/{id}/disable` |
| Trains | `GET /api/trains/search` · `GET /api/trains/runs/{id}` · `GET /api/trains/{no}/runs/{date}` · `GET /api/stations?q=` · admin: `POST /api/trains`, `POST /api/trains/{id}/runs`, `PATCH /api/trains/runs/{id}/status` |
| Availability | `GET /api/availability/runs/{id}?from&to&seatMap` · `GET …/stream` (SSE) |
| Bookings | `POST /api/bookings` · `GET /api/bookings` · `GET /api/bookings/{id}` · `GET /api/bookings/pnr/{pnr}` · `POST /api/bookings/{id}/cancel` · admin: `GET /api/admin/bookings` |
| Payments | `POST /api/payments/{bookingId}/initiate` · `POST /api/payments/verify` · `POST /api/payments/webhook` · `GET /api/payments/{bookingId}` · admin: `GET /api/admin/payments` |
| Notifications | `GET /api/notifications` · `GET /api/notifications/unread-count` · `POST /api/notifications/{id}/read` |
| Analytics (admin) | `GET /api/admin/analytics/{summary,daily,top-routes,trains,classes}?days=` |

Errors share one shape everywhere: `{timestamp, status, code, message, path, fieldErrors}`, for example `409 SEAT_UNAVAILABLE`, `429 TOO_MANY_HOLDS` or `503 TRAIN_SERVICE_UNAVAILABLE`.

---

## Deploying

**Kubernetes (kind/minikube).** Run `make build && docker compose build`, load the images into the cluster, then `kubectl apply -k infra/k8s/overlays/local`.

**AWS.** `infra/terraform` provisions a 3-AZ VPC, EKS, Multi-AZ RDS PostgreSQL, ElastiCache Redis with failover, a 3-broker MSK cluster, ECR repositories and a Secrets Manager entry. `infra/k8s/overlays/aws` swaps in the managed endpoints, the ALB ingress (1 h idle timeout for SSE) and External Secrets. `.github/workflows/ci.yml` runs build + Testcontainers tests, then pushes images per commit (GitHub OIDC → ECR) and does an approval-gated rollout.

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
admin-dashboard/        static admin UI (no build step)
infra/docker/           compose support files      infra/k8s/   Kustomize base + local/aws overlays
infra/terraform/        AWS infrastructure          load-tests/  k6      scripts/  e2e smoke test
docs/                   ARCHITECTURE.md, INTERVIEW_GUIDE.md
```
