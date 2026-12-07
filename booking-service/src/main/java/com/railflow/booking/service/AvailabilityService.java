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
    private final com.railflow.booking.repository.WaitlistRepository waitlist;
    private final com.railflow.booking.config.BookingProperties props;

    public AvailabilityResponse availability(Long runId, String from, String to, boolean includeSeatMap) {
        JourneyInfo j = trainClient.journey(runId, from, to);
        Set<String> booked = new HashSet<>(allocations.findOccupiedSeats(runId, j.fromIdx(), j.toIdx()));
        Set<String> held = locks.heldSeats(runId, j.fromIdx(), j.toIdx());
        held.removeAll(booked);

        Map<String, Set<String>> racBerthsByType = new HashMap<>();
        j.coaches().stream().map(JourneyInfo.CoachInfo::coachType).distinct().forEach(t ->
                racBerthsByType.put(t, SeatLayout.racBerths(t, j.coachesOfType(t))));
        Map<String, int[]> perClass = new LinkedHashMap<>();   // type -> [total, booked, held]
        List<CoachMap> seatMap = includeSeatMap ? new ArrayList<>() : null;
        for (JourneyInfo.CoachInfo c : j.coaches()) {
            int[] agg = perClass.computeIfAbsent(c.coachType(), k -> new int[3]);
            Set<String> racBerths = racBerthsByType.get(c.coachType());
            List<SeatStatus> seats = includeSeatMap ? new ArrayList<>(c.seatCount()) : null;
            for (int n = 1; n <= c.seatCount(); n++) {
                String id = SeatAllocator.seatId(c.coachCode(), n);
                if (racBerths.contains(id)) {           // RAC quota: not part of the CNF pool
                    if (seats != null) {
                        seats.add(new SeatStatus(id, "RAC"));
                    }
                    continue;
                }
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
        List<ClassAvailability> classes = perClass.entrySet().stream().map(e -> {
            String type = e.getKey();
            int[] agg = e.getValue();
            int available = agg[0] - agg[1] - agg[2];
            List<String> slots = SeatLayout.racSlots(racBerthsByType.get(type));
            int racFree = (int) slots.stream().filter(s -> !booked.contains(s) && !held.contains(s)).count();
            long wl = waitlist.countActive(runId, type, com.railflow.booking.domain.PassengerStatus.WL);
            String status = available > 0 ? "AVAILABLE-" + available
                    : racFree > 0 ? "RAC-" + (slots.size() - racFree + 1)
                    : wl < props.maxWaitlist() ? "WL-" + (wl + 1) : "REGRET";
            return new ClassAvailability(type, j.fares().get(type), agg[0], available, agg[2], agg[1], racFree, wl, status);
        }).toList();
        return new AvailabilityResponse(runId, j.trainNumber(), j.trainName(), j.status(), j.fromStation(),
                j.toStation(), j.departureTime(), classes, seatMap, Instant.now());
    }
}
