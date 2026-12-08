package com.railflow.train.railradar;

import com.railflow.train.domain.CoachType;
import com.railflow.train.railradar.RailRadarDtos.RouteEntry;
import com.railflow.train.railradar.RailRadarDtos.Schedule;
import java.time.LocalTime;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Translates a RailRadar timetable into RailFlow's schedule model (pure functions, no I/O).
 *
 * <ul>
 *   <li>Stop times become minute offsets from the origin departure, using the upstream day counter, so a 2-night
 *       journey keeps increasing offsets across midnight.</li>
 *   <li>Only halts become stops: seat inventory is per leg between halts, and a passenger cannot board where the
 *       train does not stop. A station visited twice (reversal loops) keeps its first visit.</li>
 *   <li>The coach list comes from the real rake composition ({@code coachPosition}, e.g. "ENG-H1-A1-B1-S1-..."),
 *       so seat maps show the actual coach codes. Non-reservable vehicles (engine, guard van, general, pantry) are
 *       skipped. With no composition, a standard rake is synthesised from the class list.</li>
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

    // H1=1A, A1=2A, B1/M1/BE1=3A or 3A economy, S1=SL, C1=CC, E1=executive chair (priced as AC1 like the demo data)
    private static final Pattern COACH = Pattern.compile("^(H|A|B|BE|M|S|C|E)(\\d{1,2})$");

    public static Plan plan(Schedule s) {
        if (s == null || s.train() == null || s.route() == null) {
            throw new IllegalArgumentException("Empty timetable");
        }
        List<RouteEntry> halts = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (RouteEntry e : s.route()) {
            if (e.station() != null && e.station().code() != null && (e.halt() || halts.isEmpty())
                    && seen.add(e.station().code().toUpperCase(Locale.ROOT))) {
                halts.add(e);
            }
        }
        if (halts.size() < 2) {
            throw new IllegalArgumentException("Timetable of " + s.train().number() + " has fewer than two halts");
        }
        RouteEntry first = halts.get(0);
        LocalTime originDep = LocalTime.parse(Objects.requireNonNull(first.departure(), "origin departure"));
        int originMin = originDep.toSecondOfDay() / 60;

        List<Stop> stops = new ArrayList<>();
        int prevKm = -1;
        int prevOffset = 0;
        for (int i = 0; i < halts.size(); i++) {
            RouteEntry e = halts.get(i);
            boolean origin = i == 0, terminus = i == halts.size() - 1;
            Integer arr = origin ? null : offset(e.arrival(), e.arrivalDay(), originMin);
            Integer dep = terminus ? null : offset(e.departure(), e.departureDay(), originMin);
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
            int km = (int) Math.round(e.distance());
            if (km <= prevKm) {
                km = prevKm + 1; // route_stops requires strictly increasing distance
            }
            prevKm = km;
            stops.add(new Stop(e.station().code().toUpperCase(Locale.ROOT), e.station().name(), arr, dep, km));
        }
        String runDays = s.train().runDays() == null || s.train().runDays().size() == 7 ? null
                : String.join(",", s.train().runDays().stream().map(d -> d.toLowerCase(Locale.ROOT)).toList());
        return new Plan(s.train().number(), truncate(s.train().name(), 100),
                truncate(s.train().type() == null ? "EXPRESS" : s.train().type(), 30), originDep, runDays, stops,
                coaches(s.train().coachPosition(), s.train().classes()));
    }

    static Integer offset(String hhmm, Integer day, int originMin) {
        if (hhmm == null || hhmm.isBlank()) {
            return null;
        }
        int t = LocalTime.parse(hhmm).toSecondOfDay() / 60;
        int d = day == null ? 1 : Math.max(day, 1);
        return (d - 1) * 1440 + t - originMin;
    }

    static List<Coach> coaches(String coachPosition, List<String> classes) {
        Map<String, Coach> byCode = new LinkedHashMap<>();
        if (coachPosition != null) {
            for (String token : coachPosition.split("-")) {
                Matcher m = COACH.matcher(token.trim().toUpperCase(Locale.ROOT));
                if (!m.matches()) {
                    continue;
                }
                CoachType type = switch (m.group(1)) {
                    case "H", "E" -> CoachType.AC1;
                    case "A" -> CoachType.AC2;
                    case "B", "BE", "M" -> CoachType.AC3;
                    case "S" -> CoachType.SL;
                    default -> CoachType.CC;
                };
                String code = m.group(1) + m.group(2);
                byCode.putIfAbsent(code, new Coach(code, type, seatsFor(type)));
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

    /** RailRadar class code for a RailFlow coach type (for live seat/fare lookups). */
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
