package com.railflow.auth.service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Brute-force protection counters. Updated with single atomic SQL statements rather than through the JPA entity:
 * parallel wrong guesses would otherwise race on the entity's {@code @Version} and lose increments.
 */
@Service
@RequiredArgsConstructor
public class LoginAttemptService {

    private final JdbcTemplate jdbc;

    /** Counts a failure; on the {@code max}-th consecutive one, locks the account until {@code lockUntil}. */
    public boolean recordFailure(UUID userId, int max, Instant lockUntil) {
        // the counter resets to 0 only in the statement that locks, so "= 0" afterwards means "we just locked it"
        Boolean justLocked = jdbc.queryForObject("""
                UPDATE users SET
                    failed_attempts = CASE WHEN failed_attempts + 1 >= ? THEN 0 ELSE failed_attempts + 1 END,
                    locked_until    = CASE WHEN failed_attempts + 1 >= ? THEN ? ELSE locked_until END
                WHERE id = ?
                RETURNING failed_attempts = 0""", Boolean.class, max, max, Timestamp.from(lockUntil), userId);
        return Boolean.TRUE.equals(justLocked);
    }

    public void reset(UUID userId) {
        jdbc.update("UPDATE users SET failed_attempts = 0, locked_until = NULL WHERE id = ?", userId);
    }
}
