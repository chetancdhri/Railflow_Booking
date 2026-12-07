package com.railflow.booking.realtime;

import com.railflow.booking.dto.BookingDtos.AvailabilityResponse;
import com.railflow.booking.service.AvailabilityService;
import java.io.IOException;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Pushes live seat availability to browsers over Server-Sent Events.
 *
 * <p>Clients may be connected to ANY booking-service replica, while the change may happen on another one. So a
 * change is published on a Redis Pub/Sub channel; every replica receives it and refreshes only the SSE clients
 * it holds. Recomputation is done once per distinct (run, segment) and not per client.
 */
@Slf4j
@Component
public class AvailabilityBroadcaster implements MessageListener {

    public static final String CHANNEL_PREFIX = "rf:availability:";
    private static final long SSE_TIMEOUT_MS = Duration.ofMinutes(30).toMillis();

    private record Subscription(SseEmitter emitter, String from, String to) {
    }

    private final StringRedisTemplate redis;
    private final AvailabilityService availability;
    private final Map<Long, Set<Subscription>> subscriptions = new ConcurrentHashMap<>();

    public AvailabilityBroadcaster(StringRedisTemplate redis, @Lazy AvailabilityService availability) {
        this.redis = redis;
        this.availability = availability;
    }

    public void publish(long runId) {
        try {
            redis.convertAndSend(CHANNEL_PREFIX + runId, "changed");
        } catch (Exception e) {
            log.debug("Availability broadcast failed for run {}: {}", runId, e.getMessage());
        }
    }

    public SseEmitter subscribe(long runId, String from, String to) {
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        Subscription sub = new Subscription(emitter, from.toUpperCase(), to.toUpperCase());
        subscriptions.computeIfAbsent(runId, k -> new CopyOnWriteArraySet<>()).add(sub);
        Runnable remove = () -> {
            Set<Subscription> set = subscriptions.get(runId);
            if (set != null) {
                set.remove(sub);
            }
        };
        emitter.onCompletion(remove);
        emitter.onTimeout(remove);
        emitter.onError(t -> remove.run());
        send(sub, availability.availability(runId, from, to, true));
        return emitter;
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        String channel = new String(message.getChannel());
        long runId = Long.parseLong(channel.substring(CHANNEL_PREFIX.length()));
        Set<Subscription> subs = subscriptions.get(runId);
        if (subs == null || subs.isEmpty()) {
            return;
        }
        Map<String, AvailabilityResponse> perSegment = new HashMap<>();
        for (Subscription sub : subs) {
            try {
                AvailabilityResponse snapshot = perSegment.computeIfAbsent(sub.from() + ">" + sub.to(),
                        k -> availability.availability(runId, sub.from(), sub.to(), true));
                send(sub, snapshot);
            } catch (Exception e) {
                log.debug("Could not refresh availability for run {}: {}", runId, e.getMessage());
            }
        }
    }

    /** Keeps idle connections alive through load balancers / proxies. */
    @Scheduled(fixedRate = 25_000)
    public void heartbeat() {
        subscriptions.values().forEach(set -> set.forEach(sub -> {
            try {
                sub.emitter().send(SseEmitter.event().comment("keep-alive"));
            } catch (IOException | IllegalStateException e) {
                set.remove(sub);
            }
        }));
    }

    private void send(Subscription sub, AvailabilityResponse data) {
        try {
            sub.emitter().send(SseEmitter.event().name("availability").data(data));
        } catch (IOException | IllegalStateException e) {
            sub.emitter().completeWithError(e);
        }
    }

    public int activeSubscriptions() {
        return subscriptions.values().stream().mapToInt(Set::size).sum();
    }
}
