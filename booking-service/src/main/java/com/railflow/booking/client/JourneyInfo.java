package com.railflow.booking.client;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** Consumer-side copy of train-service's journey contract (services do not share domain classes). */
public record JourneyInfo(Long runId, String trainNumber, String trainName, LocalDate runDate, String status,
                          int fromIdx, int toIdx, String fromStation, String toStation,
                          LocalDateTime departureTime, LocalDateTime arrivalTime, int distanceKm,
                          List<CoachInfo> coaches, Map<String, BigDecimal> fares) {

    public record CoachInfo(String coachCode, String coachType, int seatCount) {
    }

    public List<CoachInfo> coachesOfType(String coachType) {
        return coaches.stream().filter(c -> c.coachType().equalsIgnoreCase(coachType)).toList();
    }

    public boolean isCancelled() {
        return "CANCELLED".equals(status);
    }
}
