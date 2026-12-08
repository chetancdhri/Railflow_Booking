package com.railflow.train.railradar;

import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Two-age Redis cache for upstream responses.
 *
 * <p>Each entry is stored once with its fetch time and kept for the long {@code staleFor} period. A read younger than
 * {@code freshFor} is served as is; an older one is used only if the upstream cannot be reached (stale-if-error, RFC
 * 5861). On a 500-requests-a-month plan this is what keeps the product usable: timetables are effectively static, and
 * a few-hours-old seat count beats an error page.
 *
 * <p>Values are typed JSON (no polymorphic typing), so cached data can never instantiate arbitrary classes.
 */
@Slf4j
@Component
public class RailRadarCache {

    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final MeterRegistry meters;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public RailRadarCache(StringRedisTemplate redis, ObjectMapper mapper, MeterRegistry meters) {
        this(redis, mapper, meters, Clock.systemUTC());
    }

    RailRadarCache(StringRedisTemplate redis, ObjectMapper mapper, MeterRegistry meters, Clock clock) {
        this.redis = redis;
        this.mapper = mapper;
        this.meters = meters;
        this.clock = clock;
    }

    public record Entry<T>(T value, long fetchedAtMillis, boolean fresh) {
    }

    /** Stored shape: {@code <epochMillis>|<json>}. */
    public <T> Optional<Entry<T>> get(String key, JavaType type, Duration freshFor) {
        try {
            String raw = redis.opsForValue().get(redisKey(key));
            if (raw == null) {
                return Optional.empty();
            }
            int sep = raw.indexOf('|');
            long fetchedAt = Long.parseLong(raw.substring(0, sep));
            T value = mapper.readValue(raw.substring(sep + 1), type);
            boolean fresh = clock.millis() - fetchedAt < freshFor.toMillis();
            return Optional.of(new Entry<>(value, fetchedAt, fresh));
        } catch (Exception e) {
            // A corrupt or incompatible entry (e.g. after a DTO change) is a miss, never an error.
            log.debug("RailRadar cache read failed for {}: {}", key, e.toString());
            return Optional.empty();
        }
    }

    public void put(String key, Object value, Duration staleFor) {
        try {
            redis.opsForValue().set(redisKey(key), clock.millis() + "|" + mapper.writeValueAsString(value), staleFor);
        } catch (Exception e) {
            log.warn("RailRadar cache write failed for {}: {}", key, e.toString());
        }
    }

    /** Remembers that the current plan does not include an endpoint (cluster-wide, expires on its own). */
    public void lockPlan(String endpoint, Duration ttl) {
        try {
            redis.opsForValue().set("rr:plan-locked:" + endpoint, "1", ttl);
        } catch (RuntimeException e) {
            log.debug("Could not record plan lock for {}: {}", endpoint, e.toString());
        }
    }

    public boolean isPlanLocked(String endpoint) {
        try {
            return Boolean.TRUE.equals(redis.hasKey("rr:plan-locked:" + endpoint));
        } catch (RuntimeException e) {
            return false;
        }
    }

    public void count(String endpoint, String result) {
        meters.counter("railflow.railradar.cache", "endpoint", endpoint, "result", result).increment();
    }

    private static String redisKey(String key) {
        return "rr:c:" + key;
    }
}
