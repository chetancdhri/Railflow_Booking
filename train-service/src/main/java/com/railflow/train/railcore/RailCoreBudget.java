package com.railflow.train.railcore;

import com.railflow.common.web.ApiException;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * Cluster-wide request budget for the RailCore API, kept in Redis so every train-service replica draws from the same
 * allowance (RailCore's limits are per account and shared by every key).
 *
 * <p>A request is <em>reserved</em> before it is sent (atomic Lua: check the month, day and minute windows, then
 * increment all three by the request's cost), so N replicas racing at the limit can never overshoot it. RailCore does
 * not count failed requests, but a reservation is not refunded: erring low is the safe side of a hard quota.
 *
 * <p>The upstream's own counters (X-RailCore-Credits-Remaining, X-RailCore-RateLimit-Remaining) are recorded as
 * gauges so dashboards show the real remaining quota next to RailFlow's self-imposed one.
 */
@Slf4j
@Component
public class RailCoreBudget {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    /** KEYS = month, day, minute counters; ARGV = their caps, then the cost. Returns 0 ok, 1 month, 2 day, 3 minute. */
    private static final DefaultRedisScript<Long> RESERVE = new DefaultRedisScript<>("""
            local cost = tonumber(ARGV[4])
            for i = 1, 3 do
              local used = tonumber(redis.call('GET', KEYS[i]) or '0')
              if used + cost > tonumber(ARGV[i]) then return i end
            end
            local ttl = {3024000, 172800, 120}
            for i = 1, 3 do
              redis.call('INCRBY', KEYS[i], cost); redis.call('EXPIRE', KEYS[i], ttl[i])
            end
            return 0
            """, Long.class);

    private final StringRedisTemplate redis;
    private final RailCoreProperties props;
    private final Clock clock;
    private final AtomicLong upstreamCreditsRemaining = new AtomicLong(-1);
    private final AtomicLong upstreamMinuteRemaining = new AtomicLong(-1);

    @org.springframework.beans.factory.annotation.Autowired
    public RailCoreBudget(StringRedisTemplate redis, RailCoreProperties props, MeterRegistry meters) {
        this(redis, props, meters, Clock.system(IST));
    }

    RailCoreBudget(StringRedisTemplate redis, RailCoreProperties props, MeterRegistry meters, Clock clock) {
        this.redis = redis;
        this.props = props;
        this.clock = clock;
        Gauge.builder("railflow.railcore.quota.remaining", upstreamCreditsRemaining, AtomicLong::get)
                .tag("window", "month").tag("source", "upstream")
                .description("Requests left on the plan, as last reported by RailCore").register(meters);
        Gauge.builder("railflow.railcore.quota.remaining", upstreamMinuteRemaining, AtomicLong::get)
                .tag("window", "minute").tag("source", "upstream").register(meters);
        Gauge.builder("railflow.railcore.budget.used", this, RailCoreBudget::usedThisMonth)
                .tag("window", "month").description("Requests RailFlow has reserved this calendar month")
                .register(meters);
    }

    public void reserve() {
        reserve(1);
    }

    /** Reserves {@code cost} requests or throws 503 without contacting the upstream. */
    public void reserve(int cost) {
        Long result = redis.execute(RESERVE, List.of(monthKey(), dayKey(), minuteKey()),
                String.valueOf(props.monthlyBudget()), String.valueOf(props.dailyBudget()),
                String.valueOf(props.perMinuteBudget()), String.valueOf(Math.max(cost, 1)));
        if (result == null || result == 0L) {
            return;
        }
        if (result == 3L) {
            throw ApiException.unavailable("RAILCORE_RATE_LIMITED", "Live railway data is busy, please retry in a minute");
        }
        throw ApiException.unavailable("RAILCORE_BUDGET_EXHAUSTED", result == 2L
                ? "Today's live railway data allowance is used up; showing RailFlow data only"
                : "This month's live railway data allowance is used up; showing RailFlow data only");
    }

    public void recordUpstream(String creditsRemaining, String minuteRemaining) {
        parse(creditsRemaining, upstreamCreditsRemaining);
        parse(minuteRemaining, upstreamMinuteRemaining);
    }

    public long usedThisMonth() {
        return read(monthKey());
    }

    public long usedToday() {
        return read(dayKey());
    }

    private long read(String key) {
        try {
            String v = redis.opsForValue().get(key);
            return v == null ? 0 : Long.parseLong(v);
        } catch (RuntimeException e) {
            return -1; // Redis down: the gauge shows "unknown" rather than failing the scrape
        }
    }

    public Usage usage() {
        return new Usage(props.active(), usedThisMonth(), usedToday(), props.monthlyBudget(), props.dailyBudget(),
                props.perMinuteBudget(), upstreamCreditsRemaining.get(), upstreamMinuteRemaining.get());
    }

    public record Usage(boolean enabled, long usedThisMonth, long usedToday, int monthlyBudget, int dailyBudget,
                        int perMinuteBudget, long upstreamCreditsRemaining, long upstreamMinuteRemaining) {
    }

    private String monthKey() {
        return "rc:budget:month:" + YearMonth.now(clock);
    }

    private String dayKey() {
        return "rc:budget:day:" + LocalDate.now(clock);
    }

    private String minuteKey() {
        return "rc:budget:min:" + Instant.now(clock).getEpochSecond() / Duration.ofMinutes(1).toSeconds();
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
