package com.railflow.booking.service;

import com.railflow.booking.client.JourneyInfo;
import com.railflow.booking.client.TrainClient;
import com.railflow.booking.dto.BookingDtos.*;
import com.railflow.booking.lock.SeatLockService;
import com.railflow.booking.repository.SeatAllocationRepository;
import java.time.Instant;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** Real-time availability = capacity - committed (PostgreSQL) - held (Redis), computed per journey segment. */
@Service
@RequiredArgsConstructor
public class AvailabilityService {

    private final TrainClient trainClient;
    private final SeatAllocationRepository allocations;
    private final SeatLockService locks;

    public AvailabilityResponse availability(Long runId, String from, String to, boolean includeSeatMap) {
        JourneyInfo j = trainClient.journey(runId, from, to);
        Set<String> booked = new HashSet<>(allocations.findOccupiedSeats(runId, j.fromIdx(), j.toIdx()));
        Set<String> held = locks.heldSeats(runId, j.fromIdx(), j.toIdx());
        held.removeAll(booked);

        Map<String, int[]> perClass = new LinkedHashMap<>();   // type -> [total, booked, held]
        List<CoachMap> seatMap = includeSeatMap ? new ArrayList<>() : null;
        for (JourneyInfo.CoachInfo c : j.coaches()) {
            int[] agg = perClass.computeIfAbsent(c.coachType(), k -> new int[3]);
            List<SeatStatus> seats = includeSeatMap ? new ArrayList<>(c.seatCount()) : null;
            for (int n = 1; n <= c.seatCount(); n++) {
                String id = SeatAllocator.seatId(c.coachCode(), n);
                String st = booked.contains(id) ? "BOOKED" : held.contains(id) ? "HELD" : "AVAILABLE";
                agg[0]++;
                if ("BOOKED".equals(st)) {
                    agg[1]++;
                } else if ("HELD".equals(st)) {
                    agg[2]++;
                }
                if (seats != null) {
                    seats.add(new SeatStatus(id, st));
                }
            }
            if (seatMap != null) {
                seatMap.add(new CoachMap(c.coachCode(), c.coachType(), seats));
            }
        }
        List<ClassAvailability> classes = perClass.entrySet().stream()
                .map(e -> new ClassAvailability(e.getKey(), j.fares().get(e.getKey()), e.getValue()[0],
                        e.getValue()[0] - e.getValue()[1] - e.getValue()[2], e.getValue()[2], e.getValue()[1]))
                .toList();
        return new AvailabilityResponse(runId, j.trainNumber(), j.trainName(), j.status(), j.fromStation(),
                j.toStation(), j.departureTime(), classes, seatMap, Instant.now());
    }
}
