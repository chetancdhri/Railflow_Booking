package com.railflow.booking.repository;

import com.railflow.booking.domain.PassengerStatus;
import com.railflow.booking.domain.WaitlistEntry;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface WaitlistRepository extends JpaRepository<WaitlistEntry, Long> {

    @Query("select e from WaitlistEntry e where e.trainRunId = :runId and e.coachType = :coachType and e.active = true order by e.seq")
    List<WaitlistEntry> findQueue(Long runId, String coachType);

    @Query("select count(e) from WaitlistEntry e where e.trainRunId = :runId and e.coachType = :coachType "
            + "and e.kind = :kind and e.active = true")
    long countActive(Long runId, String coachType, PassengerStatus kind);

    /** 1-based position of an entry within its tier (RAC n / WL n). */
    @Query("select count(e) + 1 from WaitlistEntry e where e.trainRunId = :runId and e.coachType = :coachType "
            + "and e.kind = :kind and e.active = true and e.seq < :seq")
    long position(Long runId, String coachType, PassengerStatus kind, Long seq);

    @Query("select e from WaitlistEntry e where e.bookingId = :bookingId and e.active = true")
    List<WaitlistEntry> findActiveByBooking(UUID bookingId);

    @Modifying
    @Query("update WaitlistEntry e set e.active = false where e.bookingId = :bookingId and e.active = true")
    int deactivateForBooking(UUID bookingId);

    /** (runId, coachType) pairs that still have a queue - input for the reconciliation sweep. */
    @Query("select distinct e.trainRunId, e.coachType from WaitlistEntry e where e.active = true")
    List<Object[]> queuesWithEntries();

    /** Bookings with passengers still waitlisted on runs whose chart is due. */
    @Query(value = "SELECT DISTINCT e.booking_id FROM waitlist_entries e JOIN bookings b ON b.id = e.booking_id "
            + "WHERE e.active AND e.kind = 'WL' AND b.departure_time <= CAST(:chartBefore AS timestamp)", nativeQuery = true)
    List<UUID> bookingsToChart(String chartBefore);
}
