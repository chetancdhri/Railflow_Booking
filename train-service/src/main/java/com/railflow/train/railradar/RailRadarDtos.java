package com.railflow.train.railradar;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Map;

/**
 * Typed subset of the RailRadar v1 responses that RailFlow uses. Unknown fields are ignored so additive upstream
 * changes never break deserialization (tolerant reader).
 */
public final class RailRadarDtos {
    private RailRadarDtos() {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ErrorBody(String code, String message) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Envelope<T>(boolean success, T data, ErrorBody error, Map<String, Object> meta) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record StationRef(String code, String name, String city) {
    }

    // ---- trains between stations -------------------------------------------------------------------------------

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TrainBrief(String number, String name, String type, List<String> runDays) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BetweenStop(String code, String name, String city, String departure, String arrival, int day,
                              int sequence) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BetweenTrain(TrainBrief train, BetweenStop from, BetweenStop to, double distance, int duration,
                               int totalHaltsBetween) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BetweenData(StationRef from, StationRef to, List<BetweenTrain> trains, int count) {
    }

    // ---- schedule ----------------------------------------------------------------------------------------------

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TrainInfo(String number, String name, String type, String category, StationRef source,
                            StationRef destination, List<String> runDays, double distance, int duration,
                            String coachPosition, List<String> classes) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RouteEntry(int sequence, StationRef station, @JsonProperty("isHalt") boolean halt, String platform,
                             String arrival, Integer arrivalDay, String departure, Integer departureDay,
                             double distance) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Schedule(TrainInfo train, List<RouteEntry> route) {
    }

    // ---- live status -------------------------------------------------------------------------------------------

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record LiveLocation(String stationCode, String stationName, String status, Double distanceFromOriginKm,
                               Double speedKmh) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record LiveHalt(String stationCode, String stationName) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record LiveStop(int sequence, String stationCode, String stationName, @JsonProperty("isHalt") boolean halt,
                           String status, String platform, String scheduledArrival, String scheduledDeparture,
                           String actualArrival, String actualDeparture, Integer delayArrival,
                           Integer delayDeparture, String provenance) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record LiveStatus(String trainNumber, String trainName, String startDate, String lastUpdatedAt,
                             String status, @JsonProperty("isLive") boolean live, String trackingMode,
                             Integer delayMinutes, LiveLocation currentLocation, LiveHalt nextHalt,
                             List<LiveStop> route, List<Map<String, Object>> exceptions) {
    }

    // ---- reservation data (aggregated, non-authoritative) ------------------------------------------------------

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SeatDay(String date, String status, String statusCode, @JsonProperty("isAvailable") boolean available,
                          Integer availableSeats, Integer waitlistNumber) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SeatCalendar(String trainNumber, String trainName, String classCode, String quotaCode,
                               String generatedAt, List<SeatDay> calendar) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Fare(String trainNumber, String trainName, String distance, String generatedAt,
                       Map<String, String> breakdown) {
    }
}
