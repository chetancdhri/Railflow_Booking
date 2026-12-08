package com.railflow.train.railcore;

import com.railflow.train.domain.CoachType;
import com.railflow.train.railcore.RailCoreDtos.CoachPosition;
import com.railflow.train.railcore.RailCoreDtos.CoachSlot;
import com.railflow.train.railcore.RailCoreDtos.ScheduleStop;
import com.railflow.train.railcore.RailCoreDtos.TrainSchedule;
import java.time.LocalTime;
import java.util.*;

/**
 * Translates a RailCore timetable and rake into RailFlow's schedule model (pure functions, no I/O).
 *
 * <ul>
 *   <li>Stop times become minute offsets from the origin departure, using the upstream day counter, so a 2-night
 *       journey keeps increasing offsets across midnight.</li>
 *   <li>Only halts become stops: seat inventory is per leg between halts, and a passenger cannot board where the
 *       train does not stop. A station visited twice (reversal loops) keeps its first visit.</li>
 *   <li>The coach list comes from the real rake ({@code /trains/{n}/coach-position}), so seat maps show the actual
 *       coach codes. Only RESERVED coaches are kept (no engine, guard van, general, pantry or power car). With no
 *       composition, a standard rake is synthesised from the class list.</li>
 * </ul>
 */
public final class TimetableMapper {

    private TimetableMapper() {
    }

    public record Stop(String stationCode, String stationName, Integer arrivalOffsetMin, Integer departureOffsetMin,
                       int distanceKm) {
    }

    public record Coach(String code, CoachType type, int seats) {
    }

    public record Plan(String number, String name, String type, LocalTime originDeparture, String runDays,
                       List<Stop> stops, List<Coach> coaches) {
    }

    /** Berths per coach used for imported rakes; matches the bay layouts booking-service allocates against. */
    static int seatsFor(CoachType t) {
        return switch (t) {
            case AC1 -> 24;
            case AC2 -> 48;
            case AC3 -> 64;
            case SL -> 72;
            case CC -> 78;
        };
    }

    public static Plan plan(TrainSchedule s, CoachPosition rake) {
        if (s == null || s.stops() == null) {
            throw new IllegalArgumentException("Empty timetable");
        }
        List<ScheduleStop> ordered = new ArrayList<>(s.stops());
        ordered.sort(Comparator.comparingInt(ScheduleStop::sequence));
        List<ScheduleStop> halts = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ScheduleStop e : ordered) {
            if (e.stationCode() != null && (e.halt() || halts.isEmpty())
                    && seen.add(e.stationCode().toUpperCase(Locale.ROOT))) {
                halts.add(e);
            }
        }
        if (halts.size() < 2) {
            throw new IllegalArgumentException("Timetable of " + s.trainNumber() + " has fewer than two halts");
        }
        ScheduleStop first = halts.get(0);
        LocalTime originDep = LocalTime.parse(Objects.requireNonNull(first.departureTime(), "origin departure"));
        int originMin = originDep.toSecondOfDay() / 60;

        List<Stop> stops = new ArrayList<>();
        int prevKm = -1;
        int prevOffset = 0;
        for (int i = 0; i < halts.size(); i++) {
            ScheduleStop e = halts.get(i);
            boolean origin = i == 0, terminus = i == halts.size() - 1;
            Integer arr = origin ? null : offset(e.arrivalTime(), e.day(), originMin, prevOffset);
            Integer dep = terminus ? null : offset(e.departureTime(), e.day(), originMin, arr == null ? prevOffset : arr);
            if (origin) {
                dep = 0;
            }
            // Fill a missing side from the other one and keep time monotonic even if upstream data is patchy.
            if (!origin && arr == null) {
                arr = dep != null ? dep : prevOffset + 1;
            }
            if (!terminus && dep == null) {
                dep = arr;
            }
            if (arr != null && arr < prevOffset) {
                arr = prevOffset;
            }
            if (dep != null && arr != null && dep < arr) {
                dep = arr;
            }
            prevOffset = dep != null ? dep : arr;
            int km = e.distanceKm() == null ? prevKm + 1 : (int) Math.round(e.distanceKm());
            if (km <= prevKm) {
                km = prevKm + 1; // route_stops requires strictly increasing distance
            }
            prevKm = km;
            stops.add(new Stop(e.stationCode().toUpperCase(Locale.ROOT), e.stationName(), arr, dep, km));
        }
        String runDays = s.runningDays() == null || s.runningDays().isEmpty() || s.runningDays().size() == 7 ? null
                : String.join(",", s.runningDays().stream().map(d -> d.toLowerCase(Locale.ROOT)).toList());
        String type = rake != null && rake.trainType() != null ? rake.trainType() : "EXPRESS";
        return new Plan(s.trainNumber(), truncate(s.trainName(), 100), truncate(type, 30), originDep, runDays, stops,
                coaches(rake == null ? null : rake.coachPosition(), s.classes()));
    }

    /**
     * Minutes after the origin departure. The day counter says which night it is; when it is missing, a time
     * earlier than the previous stop's is taken to be after midnight.
     */
    static Integer offset(String hhmm, Integer day, int originMin, int notBefore) {
        if (hhmm == null || hhmm.isBlank()) {
            return null;
        }
        int t = LocalTime.parse(hhmm).toSecondOfDay() / 60;
        if (day != null && day >= 1) {
            return (day - 1) * 1440 + t - originMin;
        }
        int v = t - originMin;
        while (v < notBefore) {
            v += 1440;
        }
        return v;
    }

    static List<Coach> coaches(List<CoachSlot> rake, List<String> classes) {
        Map<String, Coach> byCode = new LinkedHashMap<>();
        if (rake != null) {
            for (CoachSlot slot : rake) {
                if (slot == null || Boolean.TRUE.equals(slot.isLocomotive()) || slot.coachName() == null
                        || !"RESERVED".equalsIgnoreCase(slot.coachType())) {
                    continue;
                }
                CoachType type = switch (slot.classCode() == null ? "" : slot.classCode().toUpperCase(Locale.ROOT)) {
                    case "1A", "EC", "FC" -> CoachType.AC1;
                    case "2A" -> CoachType.AC2;
                    case "3A", "3E" -> CoachType.AC3;
                    case "SL" -> CoachType.SL;
                    case "CC", "2S" -> CoachType.CC;
                    default -> null;
                };
                String code = slot.coachName().trim().toUpperCase(Locale.ROOT);
                if (type != null && code.matches("[A-Z]{1,3}\\d{1,2}")) {
                    byCode.putIfAbsent(code, new Coach(code, type, seatsFor(type)));
                }
            }
        }
        if (byCode.isEmpty() && classes != null) {
            for (String cls : classes) {
                switch (cls.toUpperCase(Locale.ROOT)) {
                    case "1A" -> add(byCode, "H", 1, CoachType.AC1);
                    case "2A" -> add(byCode, "A", 2, CoachType.AC2);
                    case "3A" -> add(byCode, "B", 4, CoachType.AC3);
                    case "3E" -> add(byCode, "M", 2, CoachType.AC3);
                    case "SL" -> add(byCode, "S", 6, CoachType.SL);
                    case "CC" -> add(byCode, "C", 4, CoachType.CC);
                    case "EC" -> add(byCode, "E", 1, CoachType.AC1);
                    default -> { /* unreserved 2S/GN: nothing to sell */ }
                }
            }
        }
        return List.copyOf(byCode.values());
    }

    private static void add(Map<String, Coach> into, String prefix, int count, CoachType type) {
        for (int i = 1; i <= count; i++) {
            into.putIfAbsent(prefix + i, new Coach(prefix + i, type, seatsFor(type)));
        }
    }

    private static String truncate(String s, int max) {
        return s == null ? null : s.length() <= max ? s : s.substring(0, max);
    }

    /** RailCore class code for a RailFlow coach type (for live seat/fare lookups). */
    public static String classCode(CoachType t) {
        return switch (t) {
            case AC1 -> "1A";
            case AC2 -> "2A";
            case AC3 -> "3A";
            case SL -> "SL";
            case CC -> "CC";
        };
    }
}
