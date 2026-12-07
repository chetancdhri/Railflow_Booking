package com.railflow.booking.service;

import com.railflow.booking.domain.Booking;
import com.railflow.booking.dto.BookingDtos.BookingResponse;
import com.railflow.booking.dto.BookingDtos.PassengerResponse;
import com.railflow.common.event.BookingEvent;
import com.railflow.common.event.BookingEventType;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;

public final class BookingMapper {

    /** Timetables are expressed in local railway time. */
    public static final ZoneId RAIL_ZONE = ZoneId.of("Asia/Kolkata");

    private BookingMapper() {
    }

    public static BookingResponse toResponse(Booking b) {
        return toResponse(b, java.util.Map.of());
    }

    private static String defaultStatus(com.railflow.booking.domain.Passenger p, java.util.Map<Long, String> current) {
        String s = p.getId() == null ? null : current.get(p.getId());
        if (s != null) {
            return s;
        }
        return p.getSeat() == null ? p.getStatus().name() : p.getStatus().name() + " " + p.getSeat();
    }

    public static BookingResponse toResponse(Booking b, java.util.Map<Long, String> currentStatus) {
        return new BookingResponse(b.getId(), b.getPnr(), b.getStatus().name(), b.getStatusReason(),
                b.getTrainRunId(), b.getTrainNumber(), b.getTrainName(), b.getJourneyDate(), b.getDepartureTime(),
                b.getArrivalTime(), b.getFromStation(), b.getToStation(), b.getCoachType(),
                b.getPassengers().stream()
                        .map(p -> new PassengerResponse(p.getName(), p.getAge(), p.getGender(), p.getSeat(),
                                p.getStatus().name(), defaultStatus(p, currentStatus),
                                p.getBookingStatus())).toList(),
                b.getTotalAmount(), b.getRefundAmount(), b.getRefundStatus().name(), b.getHoldExpiresAt(),
                b.getCreatedAt());
    }

    public static BookingEvent event(Booking b, BookingEventType type, BigDecimal refund, String reason) {
        return new BookingEvent(BookingEvent.newEventId(), type, b.getId(), b.getPnr(), b.getUserId(),
                b.getUserEmail(), b.getTrainRunId(), b.getTrainNumber(), b.getTrainName(), b.getJourneyDate(),
                b.getDepartureTime(), b.getFromStation(), b.getToStation(), b.getCoachType(), b.seatLabels(),
                b.getTotalAmount(), refund, reason, b.getHoldExpiresAt(), Instant.now());
    }

    public static Instant departureInstant(Booking b) {
        return b.getDepartureTime().atZone(RAIL_ZONE).toInstant();
    }
}
