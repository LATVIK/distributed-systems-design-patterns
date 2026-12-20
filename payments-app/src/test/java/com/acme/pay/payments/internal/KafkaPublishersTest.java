package com.acme.pay.payments.internal;

import com.acme.pay.payments.PaymentCompleted;
import com.acme.pay.payments.PaymentRefunded;
import com.acme.pay.shared.MerchantId;
import com.acme.pay.shared.Money;
import com.acme.pay.shared.PaymentId;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KafkaPublishersTest {

    private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule())
            .disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    @Test
    void topicsAreConfiguredWithThreePartitionsAndSingleReplica() {
        KafkaTopics topics = new KafkaTopics();
        NewTopic mainTopic = topics.paymentEvents();
        NewTopic dltTopic = topics.paymentEventsDlt();

        assertThat(mainTopic.name()).isEqualTo("payments.events");
        assertThat(mainTopic.numPartitions()).isEqualTo(3);
        assertThat(mainTopic.replicationFactor()).isEqualTo((short) 1);

        assertThat(dltTopic.name()).isEqualTo("payments.events.DLT");
        assertThat(dltTopic.numPartitions()).isEqualTo(3);
        assertThat(dltTopic.replicationFactor()).isEqualTo((short) 1);
    }

    @Test
    void buildsContractCompliantProducerRecordForCompletedAndRefunded() throws Exception {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        PaymentKafkaEventSupport support = new PaymentKafkaEventSupport(kafka, objectMapper);

        UUID paymentUuid = UUID.fromString("22222222-2222-2222-2222-222222222222");
        Instant occurredAt = Instant.parse("2026-12-17T10:00:00Z");

        ProducerRecord<String, String> completedRecord = support.toRecord(new PaymentCompleted(
                PaymentId.of(paymentUuid),
                MerchantId.of("m-1"),
                Money.of(2500L, "UAH"),
                "psp_1",
                occurredAt
        ));

        assertThat(completedRecord.topic()).isEqualTo("payments.events");
        assertThat(completedRecord.key()).isEqualTo(paymentUuid.toString());
        String eventIdHeader = new String(
                completedRecord.headers().lastHeader("event_id").value(), StandardCharsets.UTF_8
        );
        String eventTypeHeader = new String(
                completedRecord.headers().lastHeader("event_type").value(), StandardCharsets.UTF_8
        );
        assertThat(UUID.fromString(eventIdHeader)).isNotNull();
        assertThat(eventTypeHeader).isEqualTo("PaymentCompleted");

        JsonNode json = objectMapper.readTree(completedRecord.value());
        assertThat(json.has("id")).isFalse();
        assertThat(json.get("eventId").asText()).isEqualTo(eventIdHeader);
        assertThat(json.get("eventType").asText()).isEqualTo("PaymentCompleted");
        assertThat(json.get("paymentId").asText()).isEqualTo(paymentUuid.toString());
        assertThat(json.get("merchantId").asText()).isEqualTo("m-1");
        assertThat(json.get("amountMinor").asLong()).isEqualTo(2500L);
        assertThat(json.get("currency").asText()).isEqualTo("UAH");
        assertThat(Instant.parse(json.get("occurredAt").asText())).isEqualTo(occurredAt);
        assertThat(json.get("schemaVersion").asInt()).isEqualTo(1);

        ProducerRecord<String, String> refundedRecord = support.toRecord(new PaymentRefunded(
                PaymentId.of(paymentUuid),
                MerchantId.of("m-1"),
                Money.of(2500L, "UAH"),
                "psp_1",
                occurredAt.plusSeconds(300)
        ));
        assertThat(new String(refundedRecord.headers().lastHeader("event_type").value(), StandardCharsets.UTF_8))
                .isEqualTo("PaymentRefunded");
        assertThat(objectMapper.readTree(refundedRecord.value()).get("eventType").asText())
                .isEqualTo("PaymentRefunded");
    }

    @Test
    void naivePublisherSendsBeforeCheckingFailAfterPublishFault() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        when(kafka.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));

        PaymentKafkaEventSupport support = new PaymentKafkaEventSupport(kafka, objectMapper);
        PaymentEventFaults faults = new PaymentEventFaults(true, false);
        NaivePublisher publisher = new NaivePublisher(support, faults);

        PaymentCompleted event = new PaymentCompleted(
                PaymentId.newId(),
                MerchantId.of("m-1"),
                Money.of(1000L, "UAH"),
                "psp_1",
                Instant.now()
        );

        assertThatThrownBy(() -> publisher.on(event))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("fail-after-publish");

        verify(kafka).send(any(ProducerRecord.class));
    }

    @Test
    void afterCommitPublisherChecksFaultBeforeSending() {
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        when(kafka.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));

        PaymentKafkaEventSupport support = new PaymentKafkaEventSupport(kafka, objectMapper);
        PaymentEventFaults faults = mock(PaymentEventFaults.class);
        AfterCommitPublisher publisher = new AfterCommitPublisher(support, faults);

        PaymentCompleted event = new PaymentCompleted(
                PaymentId.newId(),
                MerchantId.of("m-1"),
                Money.of(1000L, "UAH"),
                "psp_1",
                Instant.now()
        );
        publisher.on(event);

        InOrder order = inOrder(faults, kafka);
        order.verify(faults).crashBeforePublishIfEnabled();
        order.verify(kafka).send(any(ProducerRecord.class));
    }
}
