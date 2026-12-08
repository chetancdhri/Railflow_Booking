# Presenting RailFlow in Interviews

## Resume bullets (pick 3–4)

- Built **RailFlow**, a distributed railway reservation platform with 7 Spring Boot microservices (API Gateway, Auth, Train, Booking, Payment, Notification, Analytics) on Kafka, Redis and PostgreSQL. It's containerised with Docker and deployable to AWS EKS through Terraform and GitHub Actions.
- Guaranteed **zero double-bookings under contention** with two layers: atomic, auto-expiring Redis Lua seat holds and a PostgreSQL `EXCLUDE` range constraint. A Testcontainers test proves this: 50 concurrent requests for one seat produce exactly 1 winner.
- Modelled **segment-level seat inventory** (per route leg), so one seat can be resold on non-overlapping legs. I also fixed a contention thundering-herd by randomising best-fit allocation, which raised fill under contention from 42/64 to ≥ 60/64 seats.
- Implemented a **choreographed saga** with a transactional outbox and idempotent consumers, covering payment confirmation, hold expiry, cancellation refunds, compensating refunds and mass refunds on train cancellation.
- Integrated payments through a **ports-and-adapters gateway** (Razorpay + sandbox) with HMAC-verified callbacks and webhooks. Added rotating refresh tokens with reuse detection, edge rate limiting and circuit breakers.
- Delivered **real-time seat maps over SSE**, fanned out across replicas via Redis Pub/Sub, a React + TypeScript passenger app, and an admin analytics dashboard backed by a CQRS read model.
- Built **RAC and waitlist with automatic promotion**: a FIFO queue per run and class, promotions serialised per queue with PostgreSQL advisory locks, RAC modelled as half-berths on the existing lock and constraint layers, and partial refunds when waitlisted passengers are dropped at charting.
- Hardened auth with **RS256 + JWKS** (only auth-service can mint tokens; rotation by `kid`, rate-limited refetch, algorithm pinning), **race-free brute-force lockout** and an **append-only audit log**.
- Integrated **live Indian Railways data** (RailCore API: real trains with class status and fares in search, timetables and coach rakes, live running status, station boards, fares and PNR) through an anti-corruption layer with a two-age stale-if-error Redis cache, single-flight, an atomic cluster-wide request budget (month, day and minute) and a circuit breaker. This made a 500-requests/month quota serve the whole product; real delays flow into the booking saga as passenger notifications.
- Added **end-to-end distributed tracing across Kafka** by persisting the W3C trace context in the outbox, so one booking click shows as a single trace across 5 services in Jaeger. Shipped a Grafana dashboard and 13 Prometheus alerts (outbox lag, refresh-token reuse, brute force, SLO breaches).

## 2-minute walkthrough

1. **Problem:** thousands of people hit "book" on the same train at 10:00. The system must never oversell, must free abandoned seats, and must keep payments and bookings consistent across services.
2. **Shape:** schedule data (static, cached) is split from inventory (volatile). Booking is the only service that touches seats.
3. **Hold:** one Lua script locks every seat-leg of the request all-or-nothing, with a 10-minute TTL. The TTL *is* the expiry mechanism.
4. **Commit:** on payment, seats are inserted into a table whose `EXCLUDE` constraint makes overlap impossible. Redis gives the speed and the DB gives the guarantee.
5. **Cross-service consistency:** outbox + idempotent consumers + a saga with compensations. Paid but lost the seat means an automatic refund.
6. **Proof:** Testcontainers concurrency tests, a k6 rush test, and an E2E script that runs the whole saga through the gateway.

## Questions you will get (and crisp answers)

**Why not `SELECT … FOR UPDATE` on seat rows?**
During a rush every request serialises on the same hot rows, connection pools drain while waiting, and an abandoned checkout holds a row lock or needs a status column plus a cleanup job. Redis gives O(1) non-blocking checks with TTL-based release. The DB constraint keeps the final guarantee.

**What if Redis loses a lock during failover?**
Then two people might both pay. At confirmation the second `INSERT` violates the exclusion constraint, so that booking becomes `FAILED` and `BOOKING_FAILED` triggers a full refund. The worst case is a refund, never an oversell. Before confirming, I also *re-assert* the lock with the same token, which catches most of these cases early.

**Why per-leg keys instead of one key per seat?**
Real trains resell seats across segments. One key per seat would block Kota→Mumbai while someone holds Delhi→Kota. Per-leg keys make conflicts exactly match overlap. The DB uses `int4range && int4range` for the same semantics.

**Isn't that a lot of keys?**
Keys = seats × legs per request. Six passengers on a 10-stop route is 60 keys in one script call, which takes microseconds. The ZSET index keeps availability reads to one call per run.

**How do you avoid the dual-write problem?**
Use the transactional outbox. The event row commits with the state change, and a relay publishes it. Kafka can deliver twice, so consumers dedupe on `(consumer, eventId)` in the same transaction as their side effects.

**How is ordering guaranteed?**
Messages are keyed by aggregate id, so ordering holds per partition. The outbox relay stops at the first failed send. Consumers also defend with state machines and status ranks (analytics never lets a late `CREATED` overwrite `CONFIRMED`).

**What if payment succeeds after the hold expired?**
That's a late confirmation: if the original token can re-acquire every seat-leg, the booking confirms. Otherwise it fails with a refund. The user is never charged for nothing.

**How would you scale to 10×?**
Shard Redis by the `{run:id}` hash tag, add Kafka partitions and consumers, put HPA on booking and the gateway, use read replicas for availability and history, partition `seat_allocations` by journey month, and add a virtual waiting room (queue tokens at the gateway) for the opening-minute spike.

**Idempotency for clients?**
`POST /bookings` requires an `Idempotency-Key`, backed by a unique `(user_id, idempotency_key)` index. A parallel race is resolved by catching the unique violation and returning the winner's booking.

**Why SSE instead of WebSockets?**
Updates flow one way (server to client), SSE works over plain HTTP through proxies and load balancers, browsers reconnect automatically, and it's simpler to secure and scale. The cross-replica fan-out uses Redis Pub/Sub.

**Security of JWT refresh?**
Refresh tokens are opaque, stored hashed, rotated on use, and grouped into families. Reusing a rotated token means it was stolen, so the whole family is revoked. Access tokens last 15 minutes and are validated locally at every hop.

**How does the waitlist work, and what stops two promotions from giving away the same berth?**
Queued passengers get a global sequence number at payment time, so the queue is FIFO. Promotion for a (run, class) runs under `pg_advisory_xact_lock`, so only one promoter per queue runs at a time on any replica, while other trains are unaffected. Each candidate berth is still claimed in Redis (someone may be checking out on it) and the allocation insert still goes through the `EXCLUDE` constraint. Three layers again: queue serialisation, hold check, DB guarantee.

**Why model RAC as half-berths?**
`B3-7A` and `B3-7B` are just two more seat ids. Locks, the exclusion constraint, the seat map and availability all work unchanged. A RAC passenger promoted to a full berth simply releases their half-berth, which the next WL passenger takes in the same transaction.

**Why RS256 instead of HS256?**
With a shared HMAC secret, every service that can verify a token can also forge one, so one compromised pod means a forged admin token. With RS256 only auth-service has the private key; the others download the public key from JWKS. Rotation is a new key with a new `kid`; verifiers re-fetch on an unknown `kid`, rate-limited so attackers cannot use random `kid`s to DoS auth-service.

**Isn't a failed-login counter racy?**
Through JPA it is: 8 parallel guesses read the same version, and optimistic locking either loses increments or fails requests. It's one atomic `UPDATE … SET failed_attempts = CASE … RETURNING`, which locks the row for microseconds. The integration test fires 8 guesses in parallel and expects exactly one `ACCOUNT_LOCKED` event.

**How do you trace through Kafka when the outbox publishes later on another thread?**
The trace context would be lost at the outbox. I store the `traceparent` in the outbox row and the relay opens a span from it before sending; Kafka instrumentation propagates it through headers to every consumer.

**Which alert would you page on first?**
Outbox lag. If the oldest unrelayed event is older than a minute, payments are succeeding but bookings aren't confirming, long before users complain. The second is refresh-token reuse, which means a token was stolen.

**You depend on a third-party API with 500 requests a month. How does that not take the product down?**
- **Spend almost nothing.** The timetable query is date-independent, so one request per station pair is cached for a week and serves every date. Stations are synced once. A train's timetable is imported once and then served locally.
- **Never surprise the quota.** A Lua script reserves from a monthly and a per-minute counter atomically in Redis before any request, so replicas can't race past it. Single-flight collapses concurrent misses.
- **Degrade, don't fail.** Expired entries are kept and served with their age when the upstream errors. The breaker ignores 4xx and budget refusals. Search falls back to RailFlow trains and says so in a header.
- **Learn from "no".** A *plan upgrade required* answer is remembered, so we don't pay to hear it again.

**How does a real delay reach a passenger?**
Reading live status compares the real delay with the stored run. A change of 5 minutes or more goes through the existing admin status path, which writes `RUN_DELAYED` to the outbox; notification-service emails everyone booked. It piggybacks on reads, so it costs no extra requests.

## Demo script (5 minutes)

1. `make up`, then open the passenger app at :3001, the admin dashboard at :3000, Mailpit at :8025 and Jaeger at :16686.
2. Book in the passenger app in one browser window while another shows the same seat map: the seats turn orange (held) then grey (booked) live.
3. Run `make smoke` and narrate: lockout + audit, the forged admin token rejected, then a small train filling up into RAC and WL, and one cancellation promoting both queues.
4. Open the slowest `POST /api/bookings` trace in Jaeger and follow it from the gateway through Kafka to the email.
5. Cancel the run from Train operations, then show the refunds and emails arriving.
6. Show `ConcurrentBookingIntegrationTest`, and point at `acquire_seat_locks.lua` and the `EXCLUDE` constraint.
