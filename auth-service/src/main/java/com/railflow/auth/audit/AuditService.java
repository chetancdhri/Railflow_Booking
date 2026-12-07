package com.railflow.auth.audit;

import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Append-only security audit trail (who, what, when, from where). Rows are written in the caller's transaction,
 * so a failed login and its audit row commit together. Each event also increments
 * {@code railflow.auth.events{event=...}}, which drives the brute-force alert in Prometheus.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuditService {

    private final JdbcTemplate jdbc;
    private final MeterRegistry metrics;
    private final Clock clock;

    public record AuditEntry(long id, Instant at, String event, UUID userId, String email, String ip, String userAgent,
                             String detail) {
    }

    public void record(AuditEvent event, UUID userId, String email, ClientInfo client, String detail) {
        ClientInfo c = client == null ? ClientInfo.UNKNOWN : client;
        jdbc.update("""
                INSERT INTO auth_audit (created_at, event, user_id, email, ip, user_agent, detail)
                VALUES (?, ?, ?, ?, ?, ?, ?)""",
                Timestamp.from(clock.instant()), event.name(), userId, email, c.ip(), c.userAgent(), detail);
        metrics.counter("railflow.auth.events", "event", event.name()).increment();
        if (event == AuditEvent.ACCOUNT_LOCKED || event == AuditEvent.REFRESH_TOKEN_REUSED) {
            log.warn("Security event {} user={} ip={}", event, userId, c.ip());
        }
    }

    public List<AuditEntry> search(UUID userId, String email, AuditEvent event, int limit, int offset) {
        StringBuilder sql = new StringBuilder("SELECT * FROM auth_audit WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (userId != null) {
            sql.append(" AND user_id = ?");
            args.add(userId);
        }
        if (email != null && !email.isBlank()) {
            sql.append(" AND email = ?");
            args.add(email.toLowerCase().trim());
        }
        if (event != null) {
            sql.append(" AND event = ?");
            args.add(event.name());
        }
        sql.append(" ORDER BY id DESC LIMIT ? OFFSET ?");
        args.add(limit);
        args.add(offset);
        return jdbc.query(sql.toString(), (rs, i) -> new AuditEntry(rs.getLong("id"),
                rs.getTimestamp("created_at").toInstant(), rs.getString("event"),
                rs.getObject("user_id", UUID.class), rs.getString("email"), rs.getString("ip"),
                rs.getString("user_agent"), rs.getString("detail")), args.toArray());
    }
}
