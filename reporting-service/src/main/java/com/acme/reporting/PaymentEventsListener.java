package com.acme.reporting;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

@Component
public class PaymentEventsListener {

    private static final String HEADER_EVENT_ID = "event_id";

    private final ObjectMapper json;
    private final StatsProjector projector;

    public PaymentEventsListener(ObjectMapper json, StatsProjector projector) {
        this.json = json;
        this.projector = projector;
    }

    @KafkaListener(topics = KafkaConfig.PAYMENTS_EVENTS_TOPIC, groupId = "reporting")
    public void on(ConsumerRecord<String, String> rec) throws JsonProcessingException {
        UUID eventId = parseEventId(rec);
        if (rec.value() == null) {
            throw new IllegalArgumentException("Payload must not be null");
        }
        PaymentEventDto event = json.readValue(rec.value(), PaymentEventDto.class);
        if (event == null) {
            throw new IllegalArgumentException("Payload must not deserialize to null");
        }
        projector.apply(eventId, event);
    }

    private static UUID parseEventId(ConsumerRecord<String, String> rec) {
        Header header = rec.headers().lastHeader(HEADER_EVENT_ID);
        if (header == null || header.value() == null) {
            throw new IllegalArgumentException("Missing required header: " + HEADER_EVENT_ID);
        }
        String raw = new String(header.value(), StandardCharsets.UTF_8).trim();
        if (raw.isEmpty()) {
            throw new IllegalArgumentException("Blank required header: " + HEADER_EVENT_ID);
        }
        return UUID.fromString(raw);
    }
}
