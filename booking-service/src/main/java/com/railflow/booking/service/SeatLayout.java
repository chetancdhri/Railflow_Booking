package com.railflow.booking.service;

import com.railflow.booking.client.JourneyInfo.CoachInfo;
import java.util.*;

/**
 * Berth layout and RAC quota.
 *
 * <p>Sleeper-style coaches repeat a bay pattern; SL/AC3 bays have 8 berths (LB MB UB LB MB UB SL SU) and AC2 bays 6
 * (LB UB LB UB SL SU). The RAC quota is the side-lower berths of the <b>last coach</b> of a class: they are held back
 * from normal allocation and, once the class is full, each is shared by two RAC passengers. A shared berth is modelled
 * as two virtual half-berths ("B3-7A", "B3-7B"), so the same exclusion constraint and Redis lock code protect them.
 */
public final class SeatLayout {

    public enum Berth { LOWER, MIDDLE, UPPER, SIDE_LOWER, SIDE_UPPER, SEAT }

    private SeatLayout() {
    }

    public static Berth berth(String coachType, int n) {
        return switch (coachType) {
            case "SL", "AC3" -> switch ((n - 1) % 8) {
                case 0, 3 -> Berth.LOWER;
                case 1, 4 -> Berth.MIDDLE;
                case 2, 5 -> Berth.UPPER;
                case 6 -> Berth.SIDE_LOWER;
                default -> Berth.SIDE_UPPER;
            };
            case "AC2" -> switch ((n - 1) % 6) {
                case 0, 2 -> Berth.LOWER;
                case 1, 3 -> Berth.UPPER;
                case 4 -> Berth.SIDE_LOWER;
                default -> Berth.SIDE_UPPER;
            };
            case "AC1" -> (n - 1) % 2 == 0 ? Berth.LOWER : Berth.UPPER;
            default -> Berth.SEAT;
        };
    }

    public static boolean hasRacQuota(String coachType) {
        return switch (coachType) {
            case "SL", "AC3", "AC2" -> true;
            default -> false;
        };
    }

    /** Physical berths reserved for RAC, e.g. {"B3-7","B3-15",...}. */
    public static Set<String> racBerths(String coachType, List<CoachInfo> coachesOfType) {
        if (!hasRacQuota(coachType) || coachesOfType.isEmpty()) {
            return Set.of();
        }
        CoachInfo last = coachesOfType.get(coachesOfType.size() - 1);
        Set<String> berths = new LinkedHashSet<>();
        for (int n = 1; n <= last.seatCount(); n++) {
            if (berth(coachType, n) == Berth.SIDE_LOWER) {
                berths.add(SeatAllocator.seatId(last.coachCode(), n));
            }
        }
        return berths;
    }

    /** Two RAC half-berths per reserved berth, in queue order. */
    public static List<String> racSlots(Set<String> racBerths) {
        List<String> slots = new ArrayList<>(racBerths.size() * 2);
        racBerths.forEach(b -> {
            slots.add(b + "A");
            slots.add(b + "B");
        });
        return slots;
    }

    public static boolean isRacSlot(String seat) {
        char last = seat.charAt(seat.length() - 1);
        return last == 'A' || last == 'B';
    }

    public static String physicalBerth(String seat) {
        return isRacSlot(seat) ? seat.substring(0, seat.length() - 1) : seat;
    }
}
