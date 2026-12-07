package com.railflow.common.messaging;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Polls unpublished outbox rows and relays them to Kafka. {@code FOR UPDATE SKIP LOCKED} lets many replicas
 * poll concurrently without publishing the same row twice in the common case; consumers are idempotent anyway
 * because delivery is at-least-once. (In production this can be swapped for Debezium CDC on the outbox table.)
 */
public class OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);

    private final JdbcTemplate jdbc;
    private final KafkaTemplate<String, String> kafka;
    private final TransactionTemplate tx;
    private final int batchSize;
    private final TraceCarrier traces;
    private final AtomicLong pending = new AtomicLong();
    private final AtomicLong oldestPendingSeconds = new AtomicLong();

    public OutboxPublisher(JdbcTemplate jdbc, KafkaTemplate<String, String> kafka, TransactionTemplate tx, int batchSize,
                           TraceCarrier traces, MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.kafka = kafka;
        this.tx = tx;
        this.batchSize = batchSize;
        this.traces = traces;
        if (metrics != null) {
            // Relay lag: the alert fires when events stop flowing (Kafka down, relay stuck) long before users notice.
            Gauge.builder("railflow.outbox.pending", pending, AtomicLong::get)
                    .description("Outbox events not yet relayed to Kafka").register(metrics);
            Gauge.builder("railflow.outbox.oldest.pending.seconds", oldestPendingSeconds, AtomicLong::get)
                    .description("Age of the oldest unrelayed outbox event").baseUnit("seconds").register(metrics);
        }
    }

    private record Row(UUID id, String topic, String key, String payload, String traceParent) {
    }

    @Scheduled(fixedDelayString = "${railflow.messaging.outbox.lag-sample-ms:10000}")
    public void sampleLag() {
        try {
            jdbc.query("SELECT count(*) AS n, COALESCE(EXTRACT(EPOCH FROM now() - min(created_at)), 0) AS age "
                    + "FROM outbox_events WHERE published_at IS NULL", rs -> {
                pending.set(rs.getLong("n"));
                oldestPendingSeconds.set(rs.getLong("age"));
            });
        } catch (Exception e) {
            log.debug("Outbox lag sample failed: {}", e.getMessage());
        }
    }

    @Scheduled(fixedDelayString = "${railflow.messaging.outbox.poll-interval-ms:500}")
    public void publishPending() {
        try {
            Integer published = tx.execute(status -> publishBatch());
            if (published != null && published > 0) {
                log.debug("Relayed {} outbox events", published);
            }
        } catch (Exception e) {
            log.warn("Outbox relay failed, will retry: {}", e.getMessage());
        }
    }

    private int publishBatch() {
        List<Row> rows = jdbc.query(
                "SELECT id, topic, event_key, payload, trace_parent FROM outbox_events WHERE published_at IS NULL "
                        + "ORDER BY created_at LIMIT ? FOR UPDATE SKIP LOCKED",
                (rs, i) -> new Row(rs.getObject("id", UUID.class), rs.getString("topic"),
                        rs.getString("event_key"), rs.getString("payload"), rs.getString("trace_parent")),
                batchSize);
        int count = 0;
        for (Row row : rows) {
            try {
                // Re-enter the originating trace; KafkaTemplate's observation then injects the headers.
                traces.continueTrace(row.traceParent(), "outbox relay " + row.topic(), () -> {
                    try {
                        return kafka.send(row.topic(), row.key(), row.payload()).get(10, TimeUnit.SECONDS);
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                });
                jdbc.update("UPDATE outbox_events SET published_at = now(), attempts = attempts + 1 WHERE id = ?", row.id());
                count++;
            } catch (Exception e) {
                // Stop at the first failure to preserve per-key ordering of the remaining rows.
                jdbc.update("UPDATE outbox_events SET attempts = attempts + 1 WHERE id = ?", row.id());
                log.warn("Failed to publish outbox event {} to {}: {}", row.id(), row.topic(), e.getMessage());
                break;
            }
        }
        return count;
    }

    /** Housekeeping: published rows are only needed for auditing for a short while. */
    @Scheduled(cron = "${railflow.messaging.outbox.cleanup-cron:0 0 3 * * *}")
    public void purgePublished() {
        int deleted = jdbc.update("DELETE FROM outbox_events WHERE published_at < now() - make_interval(days => ?)",
                (int) Duration.ofDays(7).toDays());
        log.info("Purged {} published outbox events", deleted);
    }
}
