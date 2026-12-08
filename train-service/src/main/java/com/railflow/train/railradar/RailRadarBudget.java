package com.railflow.train.railradar;

import com.railflow.common.web.ApiException;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * Cluster-wide request budget for the RailRadar API, kept in Redis so every train-service replica draws from the
 * same allowance.
 *
 * <p>A request is <em>reserved</em> before it is sent (atomic Lua: check both windows, then increment both), so N
 * replicas racing at the limit can never overshoot it. A reservation is not refunded if the call fails: the upstream
 * counts most failed calls too, and erring low is the safe side of a hard quota.
 *
 * <p>The upstream's own counters (the X-RateLimit-Remaining-* headers) are recorded as gauges so dashboards show the
 * real remaining quota next to RailFlow's self-imposed one.
 */
@Slf4j
@Component
public class RailRadarBudget {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    /** KEYS[1]=month counter, KEYS[2]=minute counter; ARGV[1]=month cap, ARGV[2]=minute cap. Returns 0 ok, 1 month, 2 minute. */
    private static final DefaultRedisScript<Long> RESERVE = new DefaultRedisScript<>("""
            local m = tonumber(redis.call('GET', KEYS[1]) or '0')
            if m >= tonumber(ARGV[1]) then return 1 end
            local n = tonumber(redis.call('GET', KEYS[2]) or '0')
            if n >= tonumber(ARGV[2]) then return 2 end
            redis.call('INCR', KEYS[1]); redis.call('EXPIRE', KEYS[1], 3024000)
            redis.call('INCR', KEYS[2]); redis.call('EXPIRE', KEYS[2], 120)
            return 0
            """, Long.class);

    private final StringRedisTemplate redis;
    private final RailRadarProperties props;
    private final Clock clock;
    private final AtomicLong upstreamRemainingMonth = new AtomicLong(-1);
    private final AtomicLong upstreamRemainingMinute = new AtomicLong(-1);

    @org.springframework.beans.factory.annotation.Autowired
    public RailRadarBudget(StringRedisTemplate redis, RailRadarProperties props, MeterRegistry meters) {
        this(redis, props, meters, Clock.system(IST));
    }

    RailRadarBudget(StringRedisTemplate redis, RailRadarProperties props, MeterRegistry meters, Clock clock) {
        this.redis = redis;
        this.props = props;
        this.clock = clock;
        Gauge.builder("railflow.railradar.quota.remaining", upstreamRemainingMonth, AtomicLong::get)
                .tag("window", "month").tag("source", "upstream")
                .description("Requests left this billing period, as last reported by RailRadar").register(meters);
        Gauge.builder("railflow.railradar.quota.remaining", upstreamRemainingMinute, AtomicLong::get)
                .tag("window", "minute").tag("source", "upstream").register(meters);
        Gauge.builder("railflow.railradar.budget.used", this, RailRadarBudget::usedThisMonth)
                .tag("window", "month").description("Requests RailFlow has reserved this calendar month")
                .register(meters);
    }

    /** Reserves one request or throws 503 RAILRADAR_BUDGET_EXHAUSTED without contacting the upstream. */
    public void reserve() {
        Long result = redis.execute(RESERVE, List.of(monthKey(), minuteKey()),
                String.valueOf(props.monthlyBudget()), String.valueOf(props.perMinuteBudget()));
        if (result != null && result == 1L) {
            throw ApiException.unavailable("RAILRADAR_BUDGET_EXHAUSTED",
                    "Live railway data quota for this month is used up; showing RailFlow data only");
        }
        if (result != null && result == 2L) {
            throw ApiException.unavailable("RAILRADAR_RATE_LIMITED",
                    "Live railway data is busy, please retry in a minute");
        }
    }

    public void recordUpstream(String remainingMonth, String remainingMinute) {
        parse(remainingMonth, upstreamRemainingMonth);
        parse(remainingMinute, upstreamRemainingMinute);
    }

    public long usedThisMonth() {
        try {
            String v = redis.opsForValue().get(monthKey());
            return v == null ? 0 : Long.parseLong(v);
        } catch (RuntimeException e) {
            return -1; // Redis down: the gauge shows "unknown" rather than failing the scrape
        }
    }

    public Usage usage() {
        return new Usage(props.active(), usedThisMonth(), props.monthlyBudget(), props.perMinuteBudget(),
                upstreamRemainingMonth.get(), upstreamRemainingMinute.get());
    }

    public record Usage(boolean enabled, long usedThisMonth, int monthlyBudget, int perMinuteBudget,
                        long upstreamRemainingMonth, long upstreamRemainingMinute) {
    }

    private String monthKey() {
        return "rr:budget:month:" + YearMonth.now(clock);
    }

    private String minuteKey() {
        return "rr:budget:min:" + Instant.now(clock).getEpochSecond() / Duration.ofMinutes(1).toSeconds();
    }

    private static void parse(String header, AtomicLong target) {
        if (header == null) {
            return;
        }
        try {
            target.set(Long.parseLong(header.trim()));
        } catch (NumberFormatException e) {
            log.debug("Ignoring malformed rate-limit header '{}'", header);
        }
    }
}
