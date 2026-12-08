# RailFlow — Architecture & Design Decisions

## 1. Requirements

**Functional:** passengers register and log in, search trains between two stations on a date, see live seat availability, hold seats, pay, receive confirmation, book RAC/waitlisted tickets on full trains and get upgraded automatically, cancel with a policy-based refund, and are notified of delays, cancellations and status upgrades. Admins manage trains and runs, publish real-time status, manage bookings and view analytics.

**Non-functional (targets):**

| Property | Target | Mechanism |
|---|---|---|
| Correctness | A seat-leg is never sold twice | Redis atomic holds + PostgreSQL `EXCLUDE` constraint |
| Read latency | Search p99 < 100 ms | Redis cache, read-heavy schedule data separated from volatile inventory |
| Write latency | Hold p95 < 300 ms under rush | One Lua round-trip, short DB transaction, no DB locks while holding seats |
| Availability | Degrade, don't fail | Circuit breakers, fail-fast 503, async email, retries + DLT |
| Consistency | Eventual across services, strong for inventory | Saga + outbox, local ACID per service |

### Back-of-envelope for a national-scale rush

- About 1.5 M bookings/day. The rush window (the "Tatkal" 10:00 opening) is about 25% of that in ~10 minutes, so ≈ **600 bookings/s** at peak, with 10–20× that in search/availability reads.
- Hold requests touch Redis once (Lua) and PostgreSQL once (a single INSERT batch). One Redis primary sustains ~100k ops/s, and a ~10-key Lua script per hold leaves ample headroom. Sharding by run via the `{run:<id>}` hash tag scales linearly in Redis Cluster.
- `seat_allocations` grows by about 3 M rows/day (2 passengers avg). It is partitioned by journey month in production (see §7) and old partitions are archived.

## 2. Service boundaries (database-per-service)

Each service owns its schema and talks to others only by **events** or a **narrow REST read**. The only synchronous dependency is `booking → train` (journey + fare), which is behind a circuit breaker and cached in Redis by train-service.

Why split `train` (schedule) from `booking` (inventory)? Schedules are static, cacheable and read-heavy. Inventory is volatile and write-contended. Separating them lets search be served from cache at any scale, while availability is computed by the inventory owner from the source of truth. This is a CQRS-style split.

## 3. Seat inventory model

A train run has stops `0..n`. A journey `A→B` occupies **legs** `[idx(A), idx(B))`. Two bookings conflict only if they share a leg on the same seat. Seat ids look like `B1-23` (coach-number).

### 3.1 Hold layer: Redis

```
rf:lock:{run:42}:B1-23:3   = <lockToken>   PX 600000      (one key per seat-leg)
rf:locks:{run:42}          = ZSET member "B1-23:3", score = expiry ms (index for availability reads)
```

- `acquire_seat_locks.lua` checks every key and sets them all only if none is held by another token. That makes it **all-or-nothing**, atomic and a single round-trip. It is **re-entrant** for the same token, which is how payment confirmation re-asserts a hold.
- `release_seat_locks.lua` does compare-and-delete, so a booking can never release locks someone else now owns.
- The `{run:42}` hash tag keeps every key of a run in one Redis Cluster slot, so multi-key scripts stay legal after sharding.
- **Automatic expiry is just the TTL.** No job is needed to free seats.

### 3.2 Commit layer: PostgreSQL

```sql
CONSTRAINT ex_no_double_booking EXCLUDE USING gist (
    train_run_id WITH =, seat WITH =, int4range(from_idx, to_idx) WITH &&
) WHERE (active)
```

Rows are inserted only when payment succeeds. The constraint makes overlapping active allocations **physically impossible**, even if Redis failed over and lost a lock, a bug slipped through, or someone ran a manual SQL insert. Cancelling flips `active=false`, which frees the range.

### 3.3 Why two layers?

| Only DB row locks | Only Redis | Redis + DB constraint (chosen) |
|---|---|---|
| Hot rows serialise every request; lock waits explode during a rush; holds need a cleanup job | Fast, but async replication can lose a lock on failover → oversell | Redis absorbs contention cheaply and expires holds itself; the DB guarantees correctness; a lost lock degrades to a **refund**, never to an oversell |

### 3.4 Allocation under contention

The allocator is pure, I/O-free code (`SeatAllocator`). It honours explicit seats, prefers a **contiguous block in the best-fit coach** (the fewest free seats that still fit, to limit fragmentation), and otherwise spreads across coaches. In the first version every concurrent request picked the same "first free block", and the integration test showed only 42 of 64 seats sold because of retry exhaustion. **Randomising the block within the best-fit coach** removed the thundering herd: the same test then filled ≥ 60/64 with zero duplicates (today the coach has 56 confirmed berths plus the RAC quota, and the test requires ≥ 52/56). Conflicting seats from a failed Lua attempt are excluded, and allocation retries up to 5 times.

### 3.5 RAC and waitlist

When a class is full the passenger can opt in (`allowWaitlist`, default true) to **RAC** (shared side-lower berth, guaranteed travel) or **WL** (no berth yet).

- **RAC quota.** For SL, 3A and 2A, the side-lower berths of the last coach of the class are reserved for RAC. Each one is two *half-berths* (`B3-7A`, `B3-7B`), and those half-berth ids are booked through the very same Redis locks and `EXCLUDE` constraint as normal berths, so RAC needs no second inventory system.
- **Allocation order** for a request: confirmed berths first, then free RAC half-berths, then the waitlist (capped at `max-waitlist`, beyond which the answer is `409 REGRET`). The class availability shown to users (`AVAILABLE-n`, `RAC-n`, `WL-n`, `REGRET`) is computed from the same rules.
- **Queue.** Paying for a RAC/WL booking inserts one `waitlist_entries` row per queued passenger with a global `BIGSERIAL` sequence, so the queue is FIFO by payment time across all bookings. A passenger's position (`WL 3`) is the count of active entries of the same kind ahead of them. Each passenger keeps the status they booked with (`WL/7`) next to the current one.
- **Promotion.** After every cancellation of a confirmed booking (and every minute as a safety-net sweep), `WaitlistService.promote(run, class)`:
  1. takes `pg_advisory_xact_lock(hash("promote:run:class"))`, so promotions for one queue are serialised across all replicas without blocking anything else;
  2. walks the queue in order. Each entry first tries a confirmed berth, then (WL only) a free RAC half-berth. A candidate is "claimed" in Redis with a short-lived token, because a passenger may be in the middle of checking out that very seat;
  3. inserts the allocation (the `EXCLUDE` constraint is still the last line of defence), releases the RAC half-berth it vacated, and emits one `WAITLIST_PROMOTED` event per booking through the outbox → email + inbox.

  One cancellation therefore cascades in one transaction: RAC 1 → confirmed, and the half-berth it frees → WL 1.
- **Charting.** `chart-lead-time` (4 h) before departure, passengers still on WL are marked `DROPPED`. They get a full refund of their share of the fare (`WAITLIST_DROPPED`, or `BOOKING_CANCELLED` if nobody on the PNR is left). payment-service supports **multiple partial refunds** per payment: each is capped at what is left, has a unique provider receipt, and is reported individually, so a later cancellation of the rest of the PNR never over-refunds.

## 4. Consistency across services

### 4.1 Transactional outbox

A state change and its event are written in **one local transaction** (`outbox_events`). `OutboxPublisher` relays rows to Kafka with `FOR UPDATE SKIP LOCKED`, so all replicas can poll safely. It stops at the first send failure to keep per-key order, and purges rows after 7 days. The producer uses `acks=all` and idempotence. (Swap-in alternative: Debezium CDC on the outbox table.)

### 4.2 Idempotent consumers

Delivery is at-least-once. Every consumer inserts `(consumer, eventId)` into `processed_events` **in the same transaction** as its side effects (`ON CONFLICT DO NOTHING`). Redelivery becomes a no-op, and failures roll the marker back so the retry is real. On top of that, state machines refuse illegal transitions, for example a second `PAYMENT_SUCCEEDED` for a CONFIRMED booking.

### 4.3 Kafka error handling

`DefaultErrorHandler` uses exponential back-off (0.5 s × 2, ≤ 15 s), then `DeadLetterPublishingRecoverer` → `<topic>-dlt`. Deserialization and validation errors skip the retries. Topics are keyed by aggregate id (booking id, run id) with 6 partitions, so order is guaranteed per aggregate and consumers scale to one instance per partition.

### 4.4 The saga

| Trigger | booking-service | payment-service |
|---|---|---|
| Hold | `PENDING_PAYMENT`, emit `BOOKING_CREATED` | create intent `CREATED` |
| User pays | — | provider order → HMAC verify → `SUCCEEDED`, emit `PAYMENT_SUCCEEDED` |
| `PAYMENT_SUCCEEDED` | re-assert Redis hold → insert allocations → `CONFIRMED` | — |
| …hold lost / constraint violation | `FAILED`, emit `BOOKING_FAILED` | **compensate: full refund** |
| …booking already cancelled | emit `BOOKING_FAILED` | refund |
| Hold TTL elapsed | sweeper → `EXPIRED`, emit `BOOKING_EXPIRED` | void intent `CANCELLED` |
| Payment arrives after expiry | **late confirmation** if the hold can be re-acquired, else `FAILED` + refund | — |
| User cancels | refund by policy (90/50/25/0% at ≥48h/≥12h/≥4h/<4h) | refund → `REFUND_COMPLETED` |
| Train cancelled (`train.events`) | cancel every booking, 100% refund | refund |
| Train delayed | fan-out `TRAIN_DELAYED` per passenger | — |
| Confirmed passenger cancels | promote RAC/WL in FIFO order, emit `WAITLIST_PROMOTED` | — |
| Chart prepared, still WL | `DROPPED`, emit `WAITLIST_DROPPED` (partial) | partial refund |

```mermaid
stateDiagram-v2
    [*] --> PENDING_PAYMENT
    PENDING_PAYMENT --> CONFIRMED: PAYMENT_SUCCEEDED
    PENDING_PAYMENT --> EXPIRED: hold TTL + grace
    PENDING_PAYMENT --> CANCELLED: user / train cancelled
    PENDING_PAYMENT --> FAILED: paid, seats lost
    EXPIRED --> CONFIRMED: late payment, hold re-acquired
    EXPIRED --> FAILED: late payment, seats gone (refund)
    CONFIRMED --> CANCELLED: cancel (policy refund) / train cancelled (full refund)
```

## 5. Real-time availability

`availability = capacity − committed (PostgreSQL range query) − held (Redis ZSET, overlapping legs)`

Browsers subscribe over SSE (`/api/availability/runs/{id}/stream`). A client can be connected to replica A while the change happens on replica B, so every change is published to Redis Pub/Sub `rf:availability:<runId>`. Each replica refreshes only its own subscribers and computes **once per distinct segment**, not once per client. A 25 s heartbeat keeps load balancers from closing idle streams (the ALB idle timeout is set to 1 h).

## 6. Security

- **RS256 access tokens (15 minutes) with a JWKS endpoint.** Only auth-service holds the private key: it is a separate Kubernetes Secret mounted into that one pod, sourced from its own Secrets Manager entry. Every other service and the gateway fetch `/.well-known/jwks.json`, cache the keys by `kid` (the RFC 7638 thumbprint), and verify locally, again in each service (zero trust inside the cluster). A compromised booking or payment pod can read tokens but cannot mint them.
  - **Rotation:** a new key has a new `kid`. A verifier that sees an unknown `kid` re-fetches the JWKS, at most once per 30 s, so forged tokens with random `kid`s cannot flood auth-service. Keys are also prefetched in the background so the reactive gateway practically never blocks an event-loop thread.
  - **Algorithm pinning:** only RS256 is accepted, and the key locator only ever returns RSA public keys, which rules out `alg: none` and the RS256→HS256 confusion attack (both covered by tests).
  - The gateway strips client-supplied `X-User-*` headers.
- **Refresh tokens:** opaque and stored as SHA-256 hashes, rotated on every use, and grouped into families. Presenting an already-rotated token revokes the whole family (theft detection).
- Login uses a constant-time dummy hash for unknown emails, which prevents user enumeration. BCrypt cost 10.
- **Brute-force lockout:** 5 consecutive wrong passwords lock the account for 15 minutes (`423 ACCOUNT_LOCKED`; even the right password is refused). The counter is updated with one atomic `UPDATE … RETURNING`, not through the JPA entity: parallel guesses would otherwise race on the optimistic-lock version and lose increments (the integration test fires 8 in parallel). Admins can unlock. Gateway rate limiting and per-IP WAF rules sit in front of this for credential stuffing across many accounts.
- **Audit log:** registrations, logins (success, failure, blocked), lockouts, refreshes, refresh-token reuse, logouts, disables and unlocks are written to `auth_audit` in the same transaction as the action, with client IP and user agent. The client IP is taken from `X-Forwarded-For` counted *from the right* by the number of trusted proxy hops, because a client can forge the left-most entries. A database trigger makes the table **append-only**, so history cannot be rewritten through the application role. Every event also increments `railflow.auth.events{event}`, which drives the brute-force and token-theft alerts.
- Payments: the browser is never trusted. Success requires an HMAC-SHA256 signature over `order_id|payment_id`, and webhooks are verified over the raw body. Comparisons are constant-time.
- Ownership checks return **404, not 403**, so the existence of others' bookings isn't leaked.
- Rate limiting uses Redis token buckets per user id (falling back to client IP), with tighter limits on booking and payment routes.
- Kubernetes: non-root, read-only root filesystem, all capabilities dropped, restricted Pod Security, a NetworkPolicy so only the gateway is reachable from outside, and secrets from AWS Secrets Manager.

## 7. Observability

| Signal | How |
|---|---|
| **Traces** | Micrometer Observation → OpenTelemetry bridge → OTLP → Jaeger (compose) or an OTel/ADOT collector (AWS, 10% head sampling). HTTP server/client, Spring Cloud Gateway, KafkaTemplate and `@KafkaListener` are instrumented. |
| **Trace across the outbox** | The relay publishes later on a scheduler thread, which would normally break the trace. `OutboxService` stores the W3C `traceparent` of the current span in `outbox_events.trace_parent`; `OutboxPublisher` re-opens a span from it before `kafka.send`, and the Kafka observation injects headers from there. Result: one trace from the click to the email (gateway → booking → relay → Kafka → payment, notification, analytics). |
| **Logs** | Every line carries `[service, traceId, requestId]`, so a log line leads straight to its trace. |
| **Metrics** | Prometheus scrapes `/actuator/prometheus`. HTTP latency histograms with SLO buckets (100/300/800 ms, 2 s); business counters (holds, confirmations by outcome, lock conflicts, promotions, drops, payments, refunds, invalid signatures, auth events); outbox depth and age of the oldest unrelayed event; Kafka listener timings; Hikari pool; circuit-breaker state. |
| **Dashboards** | Grafana is provisioned with Prometheus and Jaeger datasources and a RailFlow overview dashboard: business KPIs, booking funnel, RED per service, seat-hold latency percentiles, messaging, security and resources. |
| **Alerts** | 13 rules (`infra/docker/alerts.yml`, mirrored to a `PrometheusRule`): service down, 5xx > 2%, seat-hold p95 > 800 ms, circuit breaker open, DB pool saturation, **outbox lag > 60 s**, Kafka listener errors, payment failure spike, forged payment signatures, paid-but-failed bookings, brute force, lockout spike, **refresh-token reuse**. Each description says what to check first. |

## 7a. Real railway data (RailCore integration)

train-service fronts the RailCore Indian Railways developer API (`https://ir.railcore.tech/v1`) with an anti-corruption layer (`railcore/`), so the rest of the platform never sees the upstream's shapes. Responses that are only displayed (live status, boards, PNR, fares) are passed through in RailCore's own snake_case inside a `LiveData` envelope with their fetch time; the ones RailFlow computes with (route trains, timetables, rakes, the live delay) are read into typed records with a tolerant reader.

**Using a 500-requests-a-month quota for a whole product.** Every call goes through:

1. **Input validation**: a malformed station, train, class, quota or PNR is rejected locally instead of spending a request on a guaranteed 400.
2. **Two-age cache in Redis**: one entry per key with its fetch time. Younger than *fresh* → served. Older → refetched, but kept for a long *stale* period and served if the upstream fails (stale-if-error), flagged `stale: true` with its `asOf` time. TTLs follow how fast data changes: station lookups 30 d, timetables 7 d, rakes 3 d, route searches 6 h, fares 12 h, seats 15 min, live status and boards 2 min.
3. **Single-flight**: concurrent misses for one key share one in-flight request.
4. **Cluster-wide budget**: a Lua script checks the monthly, daily and per-minute counters and increments all three by the request's cost (vacant berths cost 3) atomically, so N replicas can never overshoot. It refuses before the request is sent.
5. **Circuit breaker** (Resilience4j): 5xx, 401, 402/429 and timeouts count. Client errors and local budget refusals do not; they say nothing about upstream health.
6. **Feature gating**: a `PLAN_ENDPOINT_DISABLED` / `SCOPE_MISSING` answer is remembered for 6 h, so a key on a smaller plan doesn't pay a request to hear "no" again.

Request count, outcome, latency, cache hit/miss/stale, RailFlow's budget and the upstream's own `X-RailCore-Credits-Remaining` / `X-RailCore-RateLimit-Remaining` are exported. Two alerts cover a low quota and a failing upstream.

**How real trains become bookable.**

- **Search.** It merges the local runs with RailCore's `/routes/trains` for the date (one cached request per route and date; RailCore applies running days and matches stations of the same city). Each real train carries RailCore's per-class status and fare summary.
- **Opening a train.** A real train becomes bookable through `POST /api/trains/open-run` with the boarding station and date. It imports the halts from `/trains/{n}/schedule` as minute offsets from the origin (the day counter keeps overnight journeys monotonic; pass-through points are skipped), builds the rake from the RESERVED coaches of `/trains/{n}/coach-position` (falling back to a standard rake from the class list), and works the origin date out from the boarding station's day offset.
- **After the first import.** Later dates of that train cost no upstream request. Concurrent imports serialise on a transaction-scoped advisory lock.
- **Stations.** RailCore has no bulk station export, so autocomplete stays a local index; a signed-in user's query with too few local matches is looked up once (`/stations/search`) and the results are stored.
- **Demo numbers.** The demo network uses an `RF` number series, so it never collides with a real train number.

**Live delays feed the saga.** Someone may read the live status of an imported train. If its delay differs from the stored one by ≥ 5 min, the run is updated through the normal admin path, which emits `RUN_DELAYED` through the outbox, and notification-service tells every booked passenger. This piggybacks on reads people already make, so it costs no extra requests.

**Security of the key.** It is read from `RAILCORE_API_KEY` and sent only as the `X-RailCore-Key` header from the server; it is never logged, returned or sent to browsers. In Kubernetes it is a secret of its own (`railflow-railcore`, from Secrets Manager via External Secrets) mounted only by train-service. `/api/rail/**` needs a signed-in user and has its own tight per-user gateway rate limit.

## 8. Scaling & failure modes

| Failure | Behaviour |
|---|---|
| train-service down | Circuit breaker opens, bookings fail fast with 503, cached search keeps working |
| Redis primary fails over and loses recent locks | The DB constraint still prevents oversell; the affected late payer gets an automatic refund |
| Redis down | Holds fail closed (503); confirmed bookings and reads from PostgreSQL unaffected |
| Kafka down | Outbox rows accumulate and are relayed on recovery — no events lost |
| Consumer crash mid-processing | Offset not committed → redelivered → idempotency guard |
| Poison message | 3–5 retries → DLT, partition keeps flowing |
| SMTP down | In-app notification stored, email marked FAILED; consumer not blocked |
| Payment webhook before browser callback (or never) | Webhook is the source of truth; both paths idempotent |
| RailCore down, slow or out of quota | Stale cached copies are served with their age; search falls back to RailFlow trains (`X-Live-Data: UNAVAILABLE`); booking imported trains is unaffected |
| Pod termination | Graceful shutdown + 10 s preStop drain, PDB, maxUnavailable 0 |

**Scaling levers:** stateless services behind HPA (booking and gateway 3→20). Kafka partitions bound consumer parallelism. Redis Cluster shards by run hash tag. Read replicas serve availability and history reads. `seat_allocations` and `bookings` are range-partitioned by journey month (the exclusion constraint stays per partition because `train_run_id` maps to one date), and analytics runs on its own database.

## 9. Known simplifications (and what production would add)

- Single PostgreSQL instance with logical DBs (locally) → separate RDS instances or clusters per critical service.
- Outbox polling → Debezium CDC for lower latency and less DB load.
- Quotas (ladies, senior citizen, tatkal), berth preferences and dynamic pricing are not modelled. RAC/WL is per class and journey segment; real systems also keep separate quota pools (e.g. remote-location quotas) and pool waitlists across segments.
- The refresh token lives in `localStorage` in the web app (access token in memory only). Production would move it to an `HttpOnly; SameSite=Strict` cookie scoped to `/api/auth`.
- Lockout is per account. Credential stuffing across many accounts is handled by rate limits and alerts here; production adds per-IP/ASN throttling at the WAF and optional CAPTCHA after failures.
- Signing keys rotate by replacing the key; publishing the old public key alongside the new one for one token lifetime (15 min) would make rotation completely seamless.
