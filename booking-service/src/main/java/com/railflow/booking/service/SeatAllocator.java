package com.railflow.booking.service;

import com.railflow.booking.client.JourneyInfo.CoachInfo;
import com.railflow.common.web.ApiException;
import java.util.*;

/**
 * Pure seat-selection policy (no I/O, fully unit-testable).
 * Strategy: explicit seats if requested; otherwise a contiguous block in a single coach using <b>best fit</b>
 * (the coach with the fewest free seats that still fits the group) to limit fragmentation; otherwise the
 * fewest coaches possible.
 *
 * <p>When a {@link Random} is supplied, the block is chosen randomly among all valid blocks of the best-fit coach.
 * Without this, every concurrent request computes the SAME "first free block" and they stampede the same seats
 * (thundering herd); randomising spreads them out so far fewer lock attempts collide.
 */
public final class SeatAllocator {

    private SeatAllocator() {
    }

    public static String seatId(String coach, int number) {
        return coach + "-" + number;
    }

    public static List<String> allocate(List<CoachInfo> coaches, Set<String> unavailable, int count,
                                        List<String> requested) {
        return allocate(coaches, unavailable, count, requested, null);
    }

    public static List<String> allocate(List<CoachInfo> coaches, Set<String> unavailable, int count,
                                        List<String> requested, Random random) {
        if (requested != null && !requested.isEmpty()) {
            return explicit(coaches, unavailable, count, requested);
        }
        Map<String, List<Integer>> freeByCoach = new LinkedHashMap<>();
        int totalFree = 0;
        for (CoachInfo c : coaches) {
            List<Integer> free = new ArrayList<>();
            for (int n = 1; n <= c.seatCount(); n++) {
                if (!unavailable.contains(seatId(c.coachCode(), n))) {
                    free.add(n);
                }
            }
            freeByCoach.put(c.coachCode(), free);
            totalFree += free.size();
        }
        if (totalFree < count) {
            throw ApiException.conflict("NOT_ENOUGH_SEATS", "Only " + totalFree + " seat(s) available in this class");
        }

        // 1) best-fit contiguous block
        String bestCoach = null;
        int bestStart = -1;
        int bestFree = Integer.MAX_VALUE;
        for (var e : freeByCoach.entrySet()) {
            int start = contiguousStart(e.getValue(), count, random);
            if (start > 0 && e.getValue().size() < bestFree) {
                bestCoach = e.getKey();
                bestStart = start;
                bestFree = e.getValue().size();
            }
        }
        if (bestCoach != null) {
            List<String> seats = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                seats.add(seatId(bestCoach, bestStart + i));
            }
            return seats;
        }
        // 2) same coach, non-contiguous; 3) spread across coaches with the most free seats first
        List<Map.Entry<String, List<Integer>>> ordered = new ArrayList<>(freeByCoach.entrySet());
        if (random != null) {
            ordered.forEach(e -> Collections.shuffle(e.getValue(), random));
        }
        ordered.sort(Comparator.comparingInt((Map.Entry<String, List<Integer>> e) -> e.getValue().size()).reversed());
        List<String> seats = new ArrayList<>(count);
        for (var e : ordered) {
            for (Integer n : e.getValue()) {
                if (seats.size() == count) {
                    return seats;
                }
                seats.add(seatId(e.getKey(), n));
            }
        }
        return seats;
    }

    /** First (or, with a Random, a random) start seat of a run of {@code count} consecutive free seats; -1 if none. */
    private static int contiguousStart(List<Integer> free, int count, Random random) {
        List<Integer> starts = new ArrayList<>();
        int runLen = 0;
        int prev = Integer.MIN_VALUE;
        for (int n : free) {
            runLen = (n == prev + 1) ? runLen + 1 : 1;
            if (runLen >= count) {
                int start = n - count + 1;
                if (random == null) {
                    return start;
                }
                starts.add(start);
            }
            prev = n;
        }
        if (starts.isEmpty()) {
            return -1;
        }
        return starts.get(random.nextInt(starts.size()));
    }

    private static List<String> explicit(List<CoachInfo> coaches, Set<String> unavailable, int count,
                                         List<String> requested) {
        if (requested.size() != count || new HashSet<>(requested).size() != count) {
            throw ApiException.badRequest("INVALID_SEAT_SELECTION", "Select exactly one distinct seat per passenger");
        }
        Set<String> valid = new HashSet<>();
        coaches.forEach(c -> {
            for (int n = 1; n <= c.seatCount(); n++) {
                valid.add(seatId(c.coachCode(), n));
            }
        });
        List<String> normalized = requested.stream().map(s -> s.trim().toUpperCase()).toList();
        for (String s : normalized) {
            if (!valid.contains(s)) {
                throw ApiException.badRequest("INVALID_SEAT", "Seat " + s + " does not exist in this class");
            }
            if (unavailable.contains(s)) {
                throw ApiException.conflict("SEAT_UNAVAILABLE", "Seat " + s + " is no longer available");
            }
        }
        return normalized;
    }
}
