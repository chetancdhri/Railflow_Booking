package com.railflow.train.railcore;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings for the RailCore Indian Railways developer API (https://ir.railcore.tech/v1).
 *
 * <p>The API key is read from the environment ({@code RAILCORE_API_KEY}) and is never logged or returned. Where an
 * egress proxy injects the credential, set it to any placeholder: the proxy overwrites the header.
 */
@ConfigurationProperties(prefix = "railflow.railcore")
public record RailCoreProperties(
        boolean enabled,
        String baseUrl,
        String apiKey,
        Duration connectTimeout,
        Duration readTimeout,
        /* Self-imposed ceilings below the plan's limits (Free: 500/month, 100/day, 60/minute). */
        int monthlyBudget,
        int dailyBudget,
        int perMinuteBudget,
        /* Look stations up on RailCore when the local table has too few matches for an autocomplete query. */
        boolean stationLookup,
        /* A live delay that differs from the stored one by at least this much republishes a TrainEvent. */
        int liveDelaySyncThresholdMinutes) {

    public RailCoreProperties {
        baseUrl = baseUrl == null || baseUrl.isBlank() ? "https://ir.railcore.tech/v1" : baseUrl;
        connectTimeout = connectTimeout == null ? Duration.ofSeconds(3) : connectTimeout;
        readTimeout = readTimeout == null ? Duration.ofSeconds(10) : readTimeout;
        monthlyBudget = monthlyBudget <= 0 ? 450 : monthlyBudget;
        dailyBudget = dailyBudget <= 0 ? 90 : dailyBudget;
        perMinuteBudget = perMinuteBudget <= 0 ? 50 : perMinuteBudget;
        liveDelaySyncThresholdMinutes = liveDelaySyncThresholdMinutes <= 0 ? 5 : liveDelaySyncThresholdMinutes;
    }

    public boolean active() {
        return enabled && apiKey != null && !apiKey.isBlank();
    }

    @Override
    public String toString() {
        return "RailCoreProperties[enabled=" + enabled + ", baseUrl=" + baseUrl + ", apiKey=****]";
    }
}
