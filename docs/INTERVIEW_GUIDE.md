# Presenting RailFlow in Interviews

## Resume bullets (pick 3–4)

- Built **RailFlow**, a distributed railway reservation platform with 7 Spring Boot microservices (API Gateway, Auth, Train, Booking, Payment, Notification, Analytics) on Kafka, Redis and PostgreSQL. It's containerised with Docker and deployable to AWS EKS through Terraform and GitHub Actions.
- Guaranteed **zero double-bookings under contention** with two layers: atomic, auto-expiring Redis Lua seat holds and a PostgreSQL `EXCLUDE` range constraint. A Testcontainers test proves this: 50 concurrent requests for one seat produce exactly 1 winner.
- Modelled **segment-level seat inventory** (per route leg), so one seat can be resold on non-overlapping legs. I also fixed a contention thundering-herd by randomising best-fit allocation, which raised fill under contention from 42/64 to ≥ 60/64 seats.
- Implemented a **choreographed saga** with a transactional outbox and idempotent consumers, covering payment confirmation, hold expiry, cancellation refunds, compensating refunds and mass refunds on train cancellation.
- Integrated payments through a **ports-and-adapters gateway** (Razorpay + sandbox) with HMAC-verified callbacks and webhooks. Added rotating refresh tokens with reuse detection, edge rate limiting and circuit breakers.
- Delivered **real-time seat maps over SSE**, fanned out across replicas via Redis Pub/Sub, plus an admin analytics dashboard backed by a CQRS read model.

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

## Demo script (5 minutes)

1. `make up`, then open the dashboard at :3000 and Mailpit at :8025.
2. Run `make smoke` and narrate each step as it prints.
3. In the dashboard, watch the live seat map for the run while you book from a terminal: seats turn orange (held), then grey (booked).
4. Cancel the run from Train operations, then show the refunds and emails arriving.
5. Show `ConcurrentBookingIntegrationTest`, and point at `acquire_seat_locks.lua` and the `EXCLUDE` constraint.
