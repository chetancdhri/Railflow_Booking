package com.railflow.booking.lock;

import java.time.Duration;
import java.util.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scripting.support.ResourceScriptSource;
import org.springframework.stereotype.Service;

/**
 * Distributed, auto-expiring seat holds in Redis.
 *
 * <p>Inventory is modelled per <b>route leg</b>: a seat booked NDLS->KOTA (legs 0) does not block KOTA->BCT
 * (legs 1..4). A hold for segment [from, to) therefore locks keys {@code seat:leg} for every leg in the range,
 * so overlapping segments conflict and disjoint ones do not. Acquisition is a single Lua script: atomic,
 * all-or-nothing, and one network round-trip regardless of passenger count. TTL gives automatic expiry when a
 * user abandons checkout — no cleanup job is needed to free the seats.
 */
@Slf4j
@Service
public class SeatLockService {

    private final StringRedisTemplate redis;
    @SuppressWarnings("rawtypes")
    private final DefaultRedisScript<List> acquireScript;
    private final DefaultRedisScript<Long> releaseScript;
    @SuppressWarnings("rawtypes")
    private final DefaultRedisScript<List> heldScript;

    public SeatLockService(StringRedisTemplate redis) {
        this.redis = redis;
        this.acquireScript = script("scripts/acquire_seat_locks.lua", List.class);
        this.releaseScript = script("scripts/release_seat_locks.lua", Long.class);
        this.heldScript = script("scripts/held_seat_legs.lua", List.class);
    }

    public record LockResult(boolean acquired, Set<String> conflictingSeats) {
    }

    @SuppressWarnings("unchecked")
    public LockResult acquire(long runId, String token, Collection<String> seats, int fromIdx, int toIdx, Duration ttl) {
        KeySet ks = keys(runId, seats, fromIdx, toIdx);
        List<String> args = new ArrayList<>(ks.members.size() + 2);
        args.add(token);
        args.add(String.valueOf(ttl.toMillis()));
        args.addAll(ks.members);
        List<String> conflicts = redis.execute(acquireScript, ks.keys, args.toArray());
        if (conflicts == null || conflicts.isEmpty()) {
            return new LockResult(true, Set.of());
        }
        Set<String> seatsInConflict = new TreeSet<>();
        conflicts.forEach(m -> seatsInConflict.add(m.substring(0, m.lastIndexOf(':'))));
        return new LockResult(false, seatsInConflict);
    }

    public long release(long runId, String token, Collection<String> seats, int fromIdx, int toIdx) {
        KeySet ks = keys(runId, seats, fromIdx, toIdx);
        List<String> args = new ArrayList<>(ks.members.size() + 1);
        args.add(token);
        args.addAll(ks.members);
        Long released = redis.execute(releaseScript, ks.keys, args.toArray());
        return released == null ? 0 : released;
    }

    /** Seats currently held (not yet committed) on any leg overlapping [fromIdx, toIdx). */
    @SuppressWarnings("unchecked")
    public Set<String> heldSeats(long runId, int fromIdx, int toIdx) {
        List<String> members = redis.execute(heldScript, List.of(indexKey(runId)));
        Set<String> held = new HashSet<>();
        if (members != null) {
            for (String m : members) {
                int sep = m.lastIndexOf(':');
                int leg = Integer.parseInt(m.substring(sep + 1));
                if (leg >= fromIdx && leg < toIdx) {
                    held.add(m.substring(0, sep));
                }
            }
        }
        return held;
    }

    private record KeySet(List<String> keys, List<String> members) {
    }

    private static KeySet keys(long runId, Collection<String> seats, int fromIdx, int toIdx) {
        if (fromIdx >= toIdx) {
            throw new IllegalArgumentException("fromIdx must be < toIdx");
        }
        String tag = hashTag(runId);
        List<String> keys = new ArrayList<>();
        List<String> members = new ArrayList<>();
        keys.add(indexKey(runId));
        for (String seat : new TreeSet<>(seats)) {        // sorted: deterministic key order
            for (int leg = fromIdx; leg < toIdx; leg++) {
                String member = seat + ":" + leg;
                members.add(member);
                keys.add("rf:lock:" + tag + ":" + member);
            }
        }
        return new KeySet(keys, members);
    }

    private static String hashTag(long runId) {
        return "{run:" + runId + "}";
    }

    static String indexKey(long runId) {
        return "rf:locks:" + hashTag(runId);
    }

    private static <T> DefaultRedisScript<T> script(String path, Class<T> type) {
        DefaultRedisScript<T> s = new DefaultRedisScript<>();
        s.setScriptSource(new ResourceScriptSource(new ClassPathResource(path)));
        s.setResultType(type);
        return s;
    }
}
