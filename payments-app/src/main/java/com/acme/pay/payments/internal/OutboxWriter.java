package com.acme.pay.payments.internal;

import com.acme.pay.payments.PaymentCompleted;
import com.acme.pay.payments.PaymentRefunded;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "events.mode", havingValue = "outbox")
class OutboxWriter {

    private final JdbcTemplate jdbcTemplate;
    private final PaymentKafkaEventSupport support;
    private final PaymentEventFaults faults;

    OutboxWriter(
            JdbcTemplate jdbcTemplate,
            PaymentKafkaEventSupport support,
            PaymentEventFaults faults
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.support = support;
        this.faults = faults;
    }

    @EventListener
    void on(PaymentCompleted event) {
        saveOutboxRecord(support.toOutboxEvent(event));
    }

    @EventListener
    void on(PaymentRefunded event) {
        saveOutboxRecord(support.toOutboxEvent(event));
    }

    private void saveOutboxRecord(PaymentKafkaEventSupport.OutboxEventData data) {
        jdbcTemplate.update(
                """
                INSERT INTO payments.outbox (event_id, aggregate_type, aggregate_id, event_type, payload)
                VALUES (?, ?, ?, ?, CAST(? AS jsonb))
                """,
                data.eventId(),
                data.aggregateType(),
                data.aggregateId(),
                data.eventType(),
                data.payloadJson()
        );
        faults.failAfterOutboxIfEnabled();
    }
}
