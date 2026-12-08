package com.railflow.train.railradar;

import com.railflow.train.repository.StationRepository;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Loads the full Indian Railways station directory (~13k stations, one upstream request) into the local stations
 * table, so autocomplete is a local index lookup that costs no quota per keystroke.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StationSyncService {

    /** Below this many rows the table is considered un-synced (the demo seed has 18). */
    static final int SYNCED_THRESHOLD = 1000;

    private final RailRadarClient railRadar;
    private final RailRadarProperties props;
    private final StationRepository stations;
    private final JdbcTemplate jdbc;
    private final StringRedisTemplate redis;

    @Async
    @EventListener(ApplicationReadyEvent.class)
    public void syncOnStartup() {
        if (!props.active() || !props.syncStationsOnStartup() || stations.count() >= SYNCED_THRESHOLD) {
            return;
        }
        trySync();
    }

    /** Retries hourly while the directory is still missing (e.g. the upstream was down at startup). */
    @Scheduled(initialDelayString = "PT1H", fixedDelayString = "PT1H")
    public void retryIfUnsynced() {
        if (props.active() && props.syncStationsOnStartup() && stations.count() < SYNCED_THRESHOLD) {
            trySync();
        }
    }

    private void trySync() {
        // One replica does it; the others see the lock and skip.
        if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(LOCK, "1", java.time.Duration.ofMinutes(10)))) {
            return;
        }
        try {
            log.info("Station directory synced: {} new stations", sync());
        } catch (RuntimeException e) {
            log.warn("Station directory sync failed, will retry: {}", e.getMessage());
            redis.delete(LOCK); // let the next attempt (any replica) run instead of waiting out the lock
        }
    }

    private static final String LOCK = "rr:lock:station-sync";

    /** Inserts stations that are not yet known; existing rows (including admin-edited ones) are left alone. */
    public int sync() {
        String directory = railRadar.stationDirectory().data();
        List<Object[]> rows = new ArrayList<>();
        for (String line : directory.split("\n")) {
            int bar = line.indexOf('|');
            if (bar <= 0) {
                continue;
            }
            String code = line.substring(0, bar).trim().toUpperCase();
            String name = line.substring(bar + 1).trim();
            if (!code.matches("[A-Z0-9]{1,10}") || name.isEmpty()) {
                continue;
            }
            name = name.length() > 100 ? name.substring(0, 100) : name;
            rows.add(new Object[]{code, name, name.length() > 60 ? name.substring(0, 60) : name});
        }
        int[][] counts = jdbc.batchUpdate("INSERT INTO stations (code, name, city, source) VALUES (?, ?, ?, 'RAILRADAR') "
                + "ON CONFLICT (code) DO NOTHING", rows, 1000, (ps, r) -> {
            ps.setString(1, (String) r[0]);
            ps.setString(2, (String) r[1]);
            ps.setString(3, (String) r[2]);
        });
        int inserted = 0;
        for (int[] batch : counts) {
            for (int c : batch) {
                inserted += Math.max(c, 0);
            }
        }
        return inserted;
    }
}
