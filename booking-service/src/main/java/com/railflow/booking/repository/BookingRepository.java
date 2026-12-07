package com.railflow.booking.repository;

import com.railflow.booking.domain.Booking;
import com.railflow.booking.domain.BookingStatus;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface BookingRepository extends JpaRepository<Booking, UUID> {

    Optional<Booking> findByUserIdAndIdempotencyKey(UUID userId, String idempotencyKey);

    Optional<Booking> findByPnr(String pnr);

    Page<Booking> findByUserIdOrderByCreatedAtDesc(UUID userId, Pageable pageable);

    long countByUserIdAndStatus(UUID userId, BookingStatus status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from Booking b where b.id = :id")
    Optional<Booking> findForUpdate(UUID id);

    @Query("select b.id from Booking b where b.trainRunId = :runId and b.status in :statuses")
    List<UUID> findIdsByRunAndStatus(Long runId, Collection<BookingStatus> statuses);

    /** Multiple expiry workers can run concurrently: each grabs a disjoint batch. */
    @Query(value = "SELECT id FROM bookings WHERE status = 'PENDING_PAYMENT' AND hold_expires_at < now() - make_interval(secs => :graceSeconds) "
            + "ORDER BY hold_expires_at LIMIT :limit FOR UPDATE SKIP LOCKED", nativeQuery = true)
    List<UUID> lockExpiredHolds(long graceSeconds, int limit);

    @Query("select b from Booking b where (:status is null or b.status = :status) "
            + "and (:runId is null or b.trainRunId = :runId) order by b.createdAt desc")
    Page<Booking> search(BookingStatus status, Long runId, Pageable pageable);
}
