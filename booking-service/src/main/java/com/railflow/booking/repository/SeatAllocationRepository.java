package com.railflow.booking.repository;

import com.railflow.booking.domain.SeatAllocation;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface SeatAllocationRepository extends JpaRepository<SeatAllocation, Long> {

    /** Seats whose committed segment overlaps [fromIdx, toIdx). */
    @Query("select a.seat from SeatAllocation a where a.trainRunId = :runId and a.active = true "
            + "and a.fromIdx < :toIdx and a.toIdx > :fromIdx")
    List<String> findOccupiedSeats(Long runId, int fromIdx, int toIdx);

    @Modifying
    @Query("update SeatAllocation a set a.active = false where a.bookingId = :bookingId and a.active = true")
    int release(UUID bookingId);

    @Modifying
    @Query("update SeatAllocation a set a.active = false where a.bookingId = :bookingId and a.seat = :seat and a.active = true")
    int releaseSeat(UUID bookingId, String seat);
}
