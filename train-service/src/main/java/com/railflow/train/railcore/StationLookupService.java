package com.railflow.train.railcore;

import com.railflow.common.web.ApiException;
import com.railflow.train.railcore.RailCoreDtos.Station;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Grows the local station table from RailCore on demand. RailCore has no bulk station export, so autocomplete stays
 * a local index lookup, and only a query with too few local matches asks RailCore once (cached 30 days per query);
 * the stations it returns are stored, so the next query for them costs nothing.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StationLookupService {

    /** Below this many local matches the query is looked up on RailCore. */
    static final int ENOUGH_LOCAL_MATCHES = 5;
    /** Shorter queries match too much to be worth a request. */
    static final int MIN_QUERY_LENGTH = 3;

    private final RailCoreClient railCore;
    private final RailCoreProperties props;
    private final JdbcTemplate jdbc;

    public boolean shouldLookUp(String query, int localMatches) {
        return props.active() && props.stationLookup() && localMatches < ENOUGH_LOCAL_MATCHES
                && query != null && query.trim().length() >= MIN_QUERY_LENGTH;
    }

    /** Fetches matches for {@code query} and inserts the unknown ones. Returns how many were new; never throws. */
    public int lookUp(String query) {
        try {
            List<Station> found = railCore.searchStations(query, 15).data().results();
            return store(found == null ? List.of() : found);
        } catch (ApiException e) {
            log.debug("Station lookup '{}' skipped: {}", query, e.getCode());
        } catch (RuntimeException e) {
            log.info("Station lookup '{}' failed: {}", query, e.toString());
        }
        return 0;
    }

    /** Inserts stations that are not yet known; existing rows (including admin-edited ones) are left alone. */
    int store(List<Station> found) {
        List<Object[]> rows = new ArrayList<>();
        for (Station s : found) {
            if (s == null || s.stationCode() == null) {
                continue;
            }
            String code = s.stationCode().trim().toUpperCase(Locale.ROOT);
            String name = first(s.displayName(), s.stationName(), code);
            String city = first(s.city(), name, code);
            if (!code.matches("[A-Z0-9]{1,10}")) {
                continue;
            }
            rows.add(new Object[]{code, cut(name, 100), cut(city, 60)});
        }
        if (rows.isEmpty()) {
            return 0;
        }
        int inserted = 0;
        for (int c : jdbc.batchUpdate("INSERT INTO stations (code, name, city, source) VALUES (?, ?, ?, 'RAILCORE') "
                + "ON CONFLICT (code) DO NOTHING", rows)) {
            inserted += Math.max(c, 0);
        }
        return inserted;
    }

    private static String first(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return "";
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
