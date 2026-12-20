package com.acme.pay.payments.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;

@Component
@ConditionalOnProperty(name = "events.mode", havingValue = "outbox")
class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private static final RowMapper<OutboxRow> OUTBOX_ROW_MAPPER = (rs, rowNum) -> new OutboxRow(
            rs.getLong("id"),
            UUID.fromString(rs.getString("event_id")),
            rs.getString("aggregate_id"),
            rs.getString("event_type"),
            rs.getString("payload")
    );

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final PaymentKafkaEventSupport support;
    private final PaymentEventFaults faults;
    private final boolean relayEnabled;

    OutboxRelay(
            JdbcTemplate jdbc,
            TransactionTemplate tx,
            PaymentKafkaEventSupport support,
            PaymentEventFaults faults,
            @Value("${outbox.relay.enabled:true}") boolean relayEnabled
    ) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.support = support;
        this.faults = faults;
        this.relayEnabled = relayEnabled;
    }

    @Scheduled(fixedDelayString = "${outbox.poll-interval-ms:200}")
    void publishBatch() {
        if (!relayEnabled) {
            return;
        }
        tx.executeWithoutResult(status -> {
            List<OutboxRow> rows = jdbc.query("""
                    SELECT id, event_id, aggregate_id, event_type, payload::text AS payload
                    FROM payments.outbox
                    WHERE published_at IS NULL
                    ORDER BY id
                    LIMIT 100
                    FOR UPDATE SKIP LOCKED
                    """, OUTBOX_ROW_MAPPER);
            for (OutboxRow row : rows) {
                support.sendAndWait(support.toRecord(
                        KafkaTopics.PAYMENTS_EVENTS_TOPIC,
                        row.eventId(),
                        row.aggregateId(),
                        row.eventType(),
                        row.payload()
                ));
                faults.crashAfterSendIfEnabled();
                jdbc.update("UPDATE payments.outbox SET published_at = now() WHERE id = ?", row.id());
            }
        });
    }

    @Scheduled(fixedDelayString = "${outbox.cleanup-interval-ms:3600000}")
    void cleanupPublished() {
        if (!relayEnabled) {
            return;
        }
        int deleted = jdbc.update(
                "DELETE FROM payments.outbox WHERE published_at < now() - interval '7 days'"
        );
        if (deleted > 0) {
            log.info("Cleaned up {} published outbox rows older than 7 days", deleted);
        }
    }

    private record OutboxRow(
            long id,
            UUID eventId,
            String aggregateId,
            String eventType,
            String payload
    ) {
    }
}
