package com.railflow.common.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Transactional outbox. Events are written to the {@code outbox_events} table inside the SAME database
 * transaction as the state change, which removes the dual-write problem (DB committed but Kafka publish lost,
 * or vice versa). {@link OutboxPublisher} relays rows to Kafka asynchronously (at-least-once).
 */
public class OutboxService {

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final TraceCarrier traces;

    public OutboxService(JdbcTemplate jdbc, ObjectMapper objectMapper, TraceCarrier traces) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.traces = traces;
    }

    public void enqueue(String topic, String key, String eventType, Object event) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Outbox events must be enqueued inside a transaction");
        }
        try {
            String payload = objectMapper.writeValueAsString(event);
            // The relay publishes later on another thread: persist the W3C traceparent so the Kafka hop and every
            // consumer stay in the trace of the request that caused the event.
            jdbc.update("INSERT INTO outbox_events (id, topic, event_key, event_type, payload, created_at, trace_parent) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                    UUID.randomUUID(), topic, key, eventType, payload, Timestamp.from(Instant.now()),
                    traces.currentTraceParent());
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Event is not serializable", e);
        }
    }
}
