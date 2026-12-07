package com.railflow.booking.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "railflow.booking")
public record BookingProperties(
        Duration holdTtl,
        Duration expiryGrace,
        int maxPassengers,
        int maxActiveHoldsPerUser,
        int allocationAttempts,
        Duration minTimeBeforeDeparture,
        String trainServiceUrl) {

    public BookingProperties {
        holdTtl = holdTtl != null ? holdTtl : Duration.ofMinutes(10);
        expiryGrace = expiryGrace != null ? expiryGrace : Duration.ofSeconds(30);
        maxPassengers = maxPassengers > 0 ? maxPassengers : 6;
        maxActiveHoldsPerUser = maxActiveHoldsPerUser > 0 ? maxActiveHoldsPerUser : 3;
        allocationAttempts = allocationAttempts > 0 ? allocationAttempts : 5;
        minTimeBeforeDeparture = minTimeBeforeDeparture != null ? minTimeBeforeDeparture : Duration.ofMinutes(30);
        trainServiceUrl = trainServiceUrl != null ? trainServiceUrl : "http://localhost:8082";
    }
}
