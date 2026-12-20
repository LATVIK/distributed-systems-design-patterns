package com.acme.pay.payments.internal;

import com.acme.pay.payments.PaymentCompleted;
import com.acme.pay.payments.PaymentRefunded;
import com.acme.pay.shared.MerchantId;
import com.acme.pay.shared.Money;
import com.acme.pay.shared.PaymentId;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Component
class PaymentKafkaEventSupport {

    static final String AGGREGATE_TYPE_PAYMENT = "Payment";
    static final String EVENT_TYPE_PAYMENT_COMPLETED = "PaymentCompleted";
    static final String EVENT_TYPE_PAYMENT_REFUNDED = "PaymentRefunded";
    static final int CURRENT_SCHEMA_VERSION = 1;
    static final String HEADER_EVENT_ID = "event_id";
    static final String HEADER_EVENT_TYPE = "event_type";
    private static final long SEND_TIMEOUT_SECONDS = 5L;

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;

    PaymentKafkaEventSupport(KafkaTemplate<String, String> kafkaTemplate, ObjectMapper objectMapper) {
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
    }

    ProducerRecord<String, String> toRecord(PaymentCompleted event) {
        return toRecord(KafkaTopics.PAYMENTS_EVENTS_TOPIC, toOutboxEvent(event));
    }

    ProducerRecord<String, String> toRecord(PaymentRefunded event) {
        return toRecord(KafkaTopics.PAYMENTS_EVENTS_TOPIC, toOutboxEvent(event));
    }

    OutboxEventData toOutboxEvent(PaymentCompleted event) {
        return buildOutboxEvent(
                EVENT_TYPE_PAYMENT_COMPLETED,
                event.paymentId(),
                event.merchantId(),
                event.amount(),
                event.completedAt()
        );
    }

    OutboxEventData toOutboxEvent(PaymentRefunded event) {
        return buildOutboxEvent(
                EVENT_TYPE_PAYMENT_REFUNDED,
                event.paymentId(),
                event.merchantId(),
                event.amount(),
                event.refundedAt()
        );
    }

    ProducerRecord<String, String> toRecord(String topic, OutboxEventData data) {
        return toRecord(topic, data.eventId(), data.aggregateId(), data.eventType(), data.payloadJson());
    }

    ProducerRecord<String, String> toRecord(
            String topic,
            UUID eventId,
            String aggregateId,
            String eventType,
            String payloadJson
    ) {
        ProducerRecord<String, String> record = new ProducerRecord<>(topic, aggregateId, payloadJson);
        record.headers().add(HEADER_EVENT_ID, eventId.toString().getBytes(StandardCharsets.UTF_8));
        record.headers().add(HEADER_EVENT_TYPE, eventType.getBytes(StandardCharsets.UTF_8));
        return record;
    }

    void sendAndWait(ProducerRecord<String, String> record) {
        try {
            kafkaTemplate.send(record).get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while publishing event to Kafka", ex);
        } catch (ExecutionException | TimeoutException ex) {
            throw new IllegalStateException("Failed to publish event to Kafka", ex);
        }
    }

    private OutboxEventData buildOutboxEvent(
            String eventType,
            PaymentId paymentId,
            MerchantId merchantId,
            Money amount,
            Instant occurredAt
    ) {
        UUID eventId = UUID.randomUUID();
        KafkaPaymentEventPayload payload = new KafkaPaymentEventPayload(
                eventId,
                eventType,
                paymentId.value(),
                merchantId.value(),
                amount.amountMinor(),
                amount.currency(),
                occurredAt,
                CURRENT_SCHEMA_VERSION
        );
        String json;
        try {
            json = objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize payment event payload", ex);
        }
        return new OutboxEventData(
                eventId,
                AGGREGATE_TYPE_PAYMENT,
                paymentId.value().toString(),
                eventType,
                json
        );
    }

    record OutboxEventData(
            UUID eventId,
            String aggregateType,
            String aggregateId,
            String eventType,
            String payloadJson
    ) {
    }

    record KafkaPaymentEventPayload(
            UUID eventId,
            String eventType,
            UUID paymentId,
            String merchantId,
            long amountMinor,
            String currency,
            Instant occurredAt,
            int schemaVersion
    ) {
    }
}
