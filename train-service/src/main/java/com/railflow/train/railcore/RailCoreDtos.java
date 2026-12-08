package com.railflow.train.railcore;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.util.List;

/**
 * Typed subset of the RailCore v1 responses that RailFlow computes with (search, timetable import, live delay
 * write-back). RailCore uses snake_case; unknown fields are ignored so additive upstream changes never break
 * deserialization (tolerant reader). Responses that are only displayed are passed through as JSON instead.
 */
public final class RailCoreDtos {
    private RailCoreDtos() {
    }

    // ---- stations ----------------------------------------------------------------------------------------------

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Station(String stationCode, String stationName, String displayName, String city, String state,
                          Double latitude, Double longitude, Boolean isMajor) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record StationSearch(String query, List<Station> results) {
    }

    // ---- trains on a route -------------------------------------------------------------------------------------

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record AvailabilityMini(String classCode, String status, String text, Integer fare, String confidence,
                                   String lastUpdatedAt) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record RouteTrain(String trainNumber, String trainName, String extendedTrainName, String fromStationCode,
                             String fromStationName, String toStationCode, String toStationName, String departureTime,
                             String arrivalTime, Integer durationMinutes, Double distanceKm, String trainType,
                             List<String> classes, List<String> runningDays, Boolean hasPantry,
                             List<AvailabilityMini> availabilitySummary) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record RouteTrains(String fromStationCode, String toStationCode, String journeyDate, String quota,
                              String matchedBy, List<RouteTrain> trains) {
    }

    // ---- timetable ---------------------------------------------------------------------------------------------

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ScheduleStop(int sequence, String stationCode, String stationName, String stopType,
                               String arrivalTime, String departureTime, Integer haltMinutes, Integer day,
                               Double distanceKm, String platformNumber, Boolean isStop) {
        /** ORIGIN, HALT and DESTINATION are halts; PASSING (or is_stop=false) is a pass-through point. */
        public boolean halt() {
            return !"PASSING".equalsIgnoreCase(stopType) && !Boolean.FALSE.equals(isStop);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record TrainSchedule(String trainNumber, String trainName, String sourceStationCode,
                                String destinationStationCode, List<String> runningDays, List<String> classes,
                                Integer totalDurationMinutes, Double distanceKm, Boolean pantry, String rakeType,
                                List<ScheduleStop> stops) {
    }

    // ---- rake --------------------------------------------------------------------------------------------------

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CoachSlot(Integer sequence, String coachName, String classCode, String className, String coachType,
                            Integer positionFromEngine, Boolean isLocomotive) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CoachPosition(String trainNumber, String trainName, String trainType, String rakeType,
                                Integer totalCoaches, String formation, List<CoachSlot> coachPosition) {
    }

    // ---- live status (the fields the delay write-back needs) ---------------------------------------------------

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record LiveSummary(String trainNumber, String journeyDate, String status, String statusText,
                              Integer delayMinutes, String currentStationCode, String currentStationName) {
    }
}
