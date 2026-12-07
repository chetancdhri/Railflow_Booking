package com.railflow.booking.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

public final class BookingDtos {
    private BookingDtos() {
    }

    public record PassengerRequest(@NotBlank @Size(max = 100) String name,
                                   @Min(1) @Max(120) int age,
                                   @NotBlank @Pattern(regexp = "M|F|O", message = "must be M, F or O") String gender) {
    }

    public record CreateBookingRequest(@NotNull Long trainRunId,
                                       @NotBlank String fromStation,
                                       @NotBlank String toStation,
                                       @NotBlank String coachType,
                                       @NotEmpty @Size(max = 6) List<@Valid PassengerRequest> passengers,
                                       /* optional explicit seat selection, e.g. ["B1-11","B1-12"] */
                                       List<String> seats,
                                       /* when the class is full: book RAC/WL instead of failing (default true) */
                                       Boolean allowWaitlist) {

        public boolean waitlistAllowed() {
            return allowWaitlist == null || allowWaitlist;
        }
    }

    /** status: CNF/RAC/WL/DROPPED; currentStatus e.g. "WL 3"; bookingStatus e.g. "WL/7" (status when booked). */
    public record PassengerResponse(String name, int age, String gender, String seat, String status,
                                    String currentStatus, String bookingStatus) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record BookingResponse(UUID id, String pnr, String status, String statusReason,
                                  Long trainRunId, String trainNumber, String trainName, LocalDate journeyDate,
                                  LocalDateTime departureTime, LocalDateTime arrivalTime,
                                  String fromStation, String toStation, String coachType,
                                  List<PassengerResponse> passengers, BigDecimal totalAmount,
                                  BigDecimal refundAmount, String refundStatus, Instant holdExpiresAt,
                                  Instant createdAt) {
    }

    /**
     * status is what a passenger would get right now: AVAILABLE-n, RAC-n, WL-n or REGRET (waitlist full).
     */
    public record ClassAvailability(String coachType, BigDecimal fare, int totalSeats, int available, int held,
                                    int booked, int racAvailable, long waitlisted, String status) {
    }

    public record SeatStatus(String seat, String status) {
    }

    public record CoachMap(String coachCode, String coachType, List<SeatStatus> seats) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AvailabilityResponse(Long runId, String trainNumber, String trainName, String runStatus,
                                       String fromStation, String toStation, LocalDateTime departureTime,
                                       List<ClassAvailability> classes, List<CoachMap> seatMap,
                                       Instant generatedAt) {
    }
}
