package com.railflow.train.railradar;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings for the RailRadar live Indian Railways data API.
 *
 * <p>The API key is never logged or returned. In a sandbox where an egress proxy injects the credential, set
 * {@code api-key} to any placeholder: the proxy overwrites the header.
 */
@ConfigurationProperties(prefix = "railflow.railradar")
public record RailRadarProperties(
        boolean enabled,
        String baseUrl,
        String apiKey,
        Duration connectTimeout,
        Duration readTimeout,
        /* Self-imposed ceilings below the plan's limits so RailFlow can never burn the whole quota. */
        int monthlyBudget,
        int perMinuteBudget,
        /* Import the full station directory (one request) when the local table looks un-synced. */
        boolean syncStationsOnStartup,
        /* A live delay that differs from the stored one by at least this much republishes a TrainEvent. */
        int liveDelaySyncThresholdMinutes) {

    public RailRadarProperties {
        baseUrl = baseUrl == null || baseUrl.isBlank() ? "https://api.railradar.in" : baseUrl;
        connectTimeout = connectTimeout == null ? Duration.ofSeconds(3) : connectTimeout;
        readTimeout = readTimeout == null ? Duration.ofSeconds(8) : readTimeout;
        monthlyBudget = monthlyBudget <= 0 ? 450 : monthlyBudget;
        perMinuteBudget = perMinuteBudget <= 0 ? 25 : perMinuteBudget;
        liveDelaySyncThresholdMinutes = liveDelaySyncThresholdMinutes <= 0 ? 5 : liveDelaySyncThresholdMinutes;
    }

    public boolean active() {
        return enabled && apiKey != null && !apiKey.isBlank();
    }

    @Override
    public String toString() {
        return "RailRadarProperties[enabled=" + enabled + ", baseUrl=" + baseUrl + ", apiKey=****]";
    }
}
