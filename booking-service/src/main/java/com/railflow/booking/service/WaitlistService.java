package com.railflow.booking.service;

import com.railflow.booking.client.JourneyInfo;
import com.railflow.booking.client.TrainClient;
import com.railflow.booking.config.BookingProperties;
import com.railflow.booking.domain.*;
import com.railflow.booking.lock.SeatLockService;
import com.railflow.booking.realtime.AvailabilityBroadcaster;
import com.railflow.booking.repository.BookingRepository;
import com.railflow.booking.repository.SeatAllocationRepository;
import com.railflow.booking.repository.WaitlistRepository;
import com.railflow.common.event.BookingEventType;
import com.railflow.common.event.Topics;
import com.railflow.common.messaging.OutboxService;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Waitlist / RAC engine.
 *
 * <p><b>Promotion</b> runs whenever committed seats are freed (cancellation) and periodically as a reconciliation
 * sweep (covers expired holds and crashes). It is serialised per (run, class) with a PostgreSQL transaction-scoped
 * advisory lock, so replicas never promote the same queue concurrently, and processes the queue in FIFO order:
 * RAC passengers move to a free CNF berth first, then waitlisted passengers move to CNF or to a free RAC half-berth.
 * Every chosen seat is also briefly locked in Redis so a promotion never grabs a seat someone is paying for.
 *
 * <p><b>Charting</b> (a few hours before departure) drops passengers that are still waitlisted and refunds them.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WaitlistService {

    private final BookingRepository bookings;
    private final SeatAllocationRepository allocations;
    private final WaitlistRepository queue;
    private final SeatLockService locks;
    private final TrainClient trainClient;
    private final OutboxService outbox;
    private final AvailabilityBroadcaster broadcaster;
    private final TransactionTemplate tx;
    private final JdbcTemplate jdbc;
    private final BookingProperties props;
    private final Clock clock;
    private final MeterRegistry metrics;

    // ------------------------------------------------------------------------------------------------- read side

    /** Current display status per passenger id: "CNF B1-12", "RAC 2 (B3-7A)", "WL 4", "DROPPED". */
    public Map<Long, String> currentStatuses(Booking b) {
        Map<Long, String> out = new HashMap<>();
        Map<Long, WaitlistEntry> entries = new HashMap<>();
        if (b.hasQueuedPassengers()) {
            queue.findActiveByBooking(b.getId()).forEach(e -> entries.put(e.getPassengerId(), e));
        }
        for (Passenger p : b.getPassengers()) {
            WaitlistEntry e = entries.get(p.getId());
            String status = switch (p.getStatus()) {
                case CNF -> "CNF " + p.getSeat();
                case RAC -> e == null ? "RAC " + p.getSeat()
                        : "RAC " + queue.position(e.getTrainRunId(), e.getCoachType(), PassengerStatus.RAC, e.getSeq())
                        + " (" + p.getSeat() + ")";
                case WL -> e == null ? "WL"
                        : "WL " + queue.position(e.getTrainRunId(), e.getCoachType(), PassengerStatus.WL, e.getSeq());
                case DROPPED -> "DROPPED";
            };
            out.put(p.getId(), status);
        }
        return out;
    }

    public long waitlisted(long runId, String coachType) {
        return queue.countActive(runId, coachType, PassengerStatus.WL);
    }

    /** Called inside the confirmation transaction: enqueue RAC/WL passengers and stamp their booking status. */
    public void enqueue(Booking b) {
        for (Passenger p : b.getPassengers()) {
            if (p.getStatus() == PassengerStatus.CNF) {
                p.setBookingStatus("CNF/" + p.getSeat());
                continue;
            }
            WaitlistEntry e = queue.saveAndFlush(WaitlistEntry.of(b, p));
            long pos = queue.position(e.getTrainRunId(), e.getCoachType(), e.getKind(), e.getSeq());
            p.setBookingStatus(p.getStatus() + "/" + pos);
        }
    }

    // ------------------------------------------------------------------------------------------------- promotion

    private record Change(UUID bookingId, String text) {
    }

    private record HeldSeat(String seat, int fromIdx, int toIdx) {
    }

    public int promote(long runId, String coachType) {
        String token = "promo-" + UUID.randomUUID();
        List<HeldSeat> held = new ArrayList<>();
        List<Change> changes = new ArrayList<>();
        try {
            tx.executeWithoutResult(status -> {
                // Serialise promotions for this queue across all replicas; released at commit/rollback.
                jdbc.queryForObject("SELECT pg_advisory_xact_lock(hashtext(?))", Object.class,
                        "promote:" + runId + ":" + coachType);
                List<WaitlistEntry> entries = queue.findQueue(runId, coachType);
                if (entries.isEmpty()) {
                    return;
                }
                Booking sample = bookings.findById(entries.get(0).getBookingId()).orElseThrow();
                JourneyInfo journey = trainClient.journey(runId, sample.getFromStation(), sample.getToStation());
                if (journey.isCancelled()) {
                    return;
                }
                List<JourneyInfo.CoachInfo> coaches = journey.coachesOfType(coachType);
                Set<String> racBerths = SeatLayout.racBerths(coachType, coaches);
                List<String> racSlots = SeatLayout.racSlots(racBerths);

                for (WaitlistEntry e : entries) {
                    Booking b = bookings.findForUpdate(e.getBookingId()).orElseThrow();
                    if (b.getStatus() != BookingStatus.CONFIRMED) {
                        e.setActive(false);
                        continue;
                    }
                    Passenger p = b.getPassengers().stream().filter(x -> x.getId().equals(e.getPassengerId()))
                            .findFirst().orElseThrow();
                    Set<String> taken = new HashSet<>(allocations.findOccupiedSeats(runId, e.getFromIdx(), e.getToIdx()));
                    taken.addAll(locks.heldSeats(runId, e.getFromIdx(), e.getToIdx()));

                    String before = p.getStatus() == PassengerStatus.RAC ? "RAC" : "WL";
                    String cnf = claim(runId, token, e, cnfCandidates(coaches, taken, racBerths), held);
                    if (cnf != null) {
                        if (p.getSeat() != null) {
                            allocations.releaseSeat(b.getId(), p.getSeat());   // give back the RAC half-berth
                        }
                        allocations.saveAndFlush(SeatAllocation.of(b, cnf));
                        p.setSeat(cnf);
                        p.setStatus(PassengerStatus.CNF);
                        e.setActive(false);
                        changes.add(new Change(b.getId(), p.getName() + ": " + before + " -> CNF " + cnf));
                    } else if (p.getStatus() == PassengerStatus.WL) {
                        List<String> freeRac = racSlots.stream().filter(s -> !taken.contains(s)).toList();
                        String rac = claim(runId, token, e, freeRac, held);
                        if (rac != null) {
                            allocations.saveAndFlush(SeatAllocation.of(b, rac));
                            p.setSeat(rac);
                            p.setStatus(PassengerStatus.RAC);
                            e.setKind(PassengerStatus.RAC);
                            changes.add(new Change(b.getId(), p.getName() + ": WL -> RAC " + rac));
                        }
                    }
                    b.setUpdatedAt(clock.instant());
                }
                // One notification per booking, summarising all of its passengers' moves.
                Map<UUID, List<String>> byBooking = new LinkedHashMap<>();
                changes.forEach(c -> byBooking.computeIfAbsent(c.bookingId(), k -> new ArrayList<>()).add(c.text()));
                byBooking.forEach((id, texts) -> {
                    Booking b = bookings.findById(id).orElseThrow();
                    outbox.enqueue(Topics.BOOKING_EVENTS, id.toString(), BookingEventType.WAITLIST_PROMOTED.name(),
                            BookingMapper.event(b, BookingEventType.WAITLIST_PROMOTED, null, String.join("; ", texts)));
                });
            });
        } finally {
            held.forEach(h -> locks.release(runId, token, List.of(h.seat()), h.fromIdx(), h.toIdx()));
        }
        if (!changes.isEmpty()) {
            metrics.counter("railflow.waitlist.promotions").increment(changes.size());
            log.info("Promoted {} passenger(s) on run {} {}", changes.size(), runId, coachType);
            broadcaster.publish(runId);
        }
        return changes.size();
    }

    private static List<String> cnfCandidates(List<JourneyInfo.CoachInfo> coaches, Set<String> taken, Set<String> racBerths) {
        List<String> free = new ArrayList<>();
        for (JourneyInfo.CoachInfo c : coaches) {
            for (int n = 1; n <= c.seatCount(); n++) {
                String id = SeatAllocator.seatId(c.coachCode(), n);
                if (!taken.contains(id) && !racBerths.contains(id)) {
                    free.add(id);
                }
            }
        }
        return free;
    }

    /** Lock the first candidate we can get in Redis (skipping seats someone is checking out with). */
    private String claim(long runId, String token, WaitlistEntry e, List<String> candidates, List<HeldSeat> held) {
        for (String seat : candidates) {
            if (locks.acquire(runId, token, List.of(seat), e.getFromIdx(), e.getToIdx(), Duration.ofSeconds(30)).acquired()) {
                held.add(new HeldSeat(seat, e.getFromIdx(), e.getToIdx()));
                return seat;
            }
        }
        return null;
    }

    /** Safety net: promotes every non-empty queue (seats freed by expired holds, crashed triggers, ...). */
    @Scheduled(fixedDelayString = "${railflow.booking.waitlist-sweep-ms:60000}", initialDelay = 20_000)
    public void reconcile() {
        for (Object[] q : queue.queuesWithEntries()) {
            try {
                promote((Long) q[0], (String) q[1]);
            } catch (Exception ex) {
                log.warn("Promotion sweep failed for run {} {}: {}", q[0], q[1], ex.getMessage());
            }
        }
    }

    // ------------------------------------------------------------------------------------------------- charting

    @Scheduled(fixedDelayString = "${railflow.booking.chart-scan-ms:60000}", initialDelay = 30_000)
    public void prepareCharts() {
        LocalDateTime chartBefore = LocalDateTime.now(clock.withZone(BookingMapper.RAIL_ZONE)).plus(props.chartLeadTime());
        for (UUID id : queue.bookingsToChart(chartBefore.toString().replace('T', ' '))) {
            try {
                dropWaitlisted(id);
            } catch (Exception ex) {
                log.warn("Charting failed for booking {}: {}", id, ex.getMessage());
            }
        }
    }

    public void dropWaitlisted(UUID bookingId) {
        tx.executeWithoutResult(status -> {
            Booking b = bookings.findForUpdate(bookingId).orElseThrow();
            List<Passenger> wl = b.getPassengers().stream().filter(p -> p.getStatus() == PassengerStatus.WL).toList();
            if (wl.isEmpty() || b.getStatus() != BookingStatus.CONFIRMED) {
                return;
            }
            Set<Long> ids = new HashSet<>();
            wl.forEach(p -> {
                p.setStatus(PassengerStatus.DROPPED);
                ids.add(p.getId());
            });
            queue.findActiveByBooking(b.getId()).stream().filter(e -> ids.contains(e.getPassengerId()))
                    .forEach(e -> e.setActive(false));
            BigDecimal refund = b.farePerPassenger().multiply(BigDecimal.valueOf(wl.size()));
            b.setRefundAmount(b.getRefundAmount().add(refund));
            b.setRefundStatus(RefundStatus.PENDING);
            boolean everyoneDropped = wl.size() == b.getPassengers().size();
            String reason = wl.size() + " waitlisted passenger(s) not confirmed at chart preparation";
            if (everyoneDropped) {
                allocations.release(b.getId());
                b.transitionTo(BookingStatus.CANCELLED, reason, clock.instant());
                outbox.enqueue(Topics.BOOKING_EVENTS, b.getId().toString(), BookingEventType.BOOKING_CANCELLED.name(),
                        BookingMapper.event(b, BookingEventType.BOOKING_CANCELLED, refund, reason));
            } else {
                b.setUpdatedAt(clock.instant());
                outbox.enqueue(Topics.BOOKING_EVENTS, b.getId().toString(), BookingEventType.WAITLIST_DROPPED.name(),
                        BookingMapper.event(b, BookingEventType.WAITLIST_DROPPED, refund, reason));
            }
            metrics.counter("railflow.waitlist.dropped").increment(wl.size());
        });
    }
}
