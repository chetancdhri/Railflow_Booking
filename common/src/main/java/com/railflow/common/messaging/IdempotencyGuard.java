package com.railflow.common.messaging;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Idempotent-consumer pattern: records (consumer, eventId) in the same transaction as the side effects.
 * If the listener fails, the marker is rolled back and the redelivered message is processed again;
 * if it succeeds, any redelivery is detected and skipped.
 */
public class IdempotencyGuard {

    private final JdbcTemplate jdbc;

    public IdempotencyGuard(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** @return true if this is the first time the event is seen by the consumer */
    public boolean firstTime(String consumer, String eventId) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("IdempotencyGuard must be used inside a transaction");
        }
        return jdbc.update("INSERT INTO processed_events (consumer, event_id, processed_at) VALUES (?, ?, now()) "
                + "ON CONFLICT DO NOTHING", consumer, eventId) == 1;
    }
}
