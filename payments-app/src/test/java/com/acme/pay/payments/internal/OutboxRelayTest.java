package com.acme.pay.payments.internal;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class OutboxRelayTest {

    private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());

    @Test
    @SuppressWarnings("unchecked")
    void publishBatchSendsRecordChecksFaultAndMarksPublishedInOrder() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TransactionTemplate tx = mock(TransactionTemplate.class);
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        PaymentEventFaults faults = mock(PaymentEventFaults.class);

        when(kafka.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));

        UUID eventId = UUID.randomUUID();
        doAnswer(invocation -> {
            Consumer<TransactionStatus> action = invocation.getArgument(0);
            action.accept(mock(TransactionStatus.class));
            return null;
        }).when(tx).executeWithoutResult(any());

        when(jdbc.query(anyString(), any(RowMapper.class))).thenAnswer(invocation -> {
            RowMapper<?> mapper = invocation.getArgument(1);
            var rs = mock(java.sql.ResultSet.class);
            when(rs.getLong("id")).thenReturn(42L);
            when(rs.getString("event_id")).thenReturn(eventId.toString());
            when(rs.getString("aggregate_id")).thenReturn("22222222-2222-2222-2222-222222222222");
            when(rs.getString("event_type")).thenReturn("PaymentCompleted");
            when(rs.getString("payload")).thenReturn("{\"eventId\":\"" + eventId + "\"}");
            return List.of(mapper.mapRow(rs, 0));
        });

        PaymentKafkaEventSupport support = new PaymentKafkaEventSupport(kafka, objectMapper);
        OutboxRelay relay = new OutboxRelay(jdbc, tx, support, faults, true);

        relay.publishBatch();

        InOrder order = inOrder(kafka, faults, jdbc);
        order.verify(kafka).send(any(ProducerRecord.class));
        order.verify(faults).crashAfterSendIfEnabled();
        order.verify(jdbc).update(contains("UPDATE payments.outbox SET published_at = now()"), eq(42L));
    }

    @Test
    void cleanupPublishedDeletesRowsOlderThanSevenDays() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TransactionTemplate tx = mock(TransactionTemplate.class);
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        PaymentKafkaEventSupport support = new PaymentKafkaEventSupport(kafka, objectMapper);
        PaymentEventFaults faults = new PaymentEventFaults(false, false);

        when(jdbc.update(contains("DELETE FROM payments.outbox"))).thenReturn(3);

        OutboxRelay relay = new OutboxRelay(jdbc, tx, support, faults, true);
        relay.cleanupPublished();

        verify(jdbc).update("DELETE FROM payments.outbox WHERE published_at < now() - interval '7 days'");
    }

    @Test
    void disabledRelaySkipsPublishAndCleanup() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TransactionTemplate tx = mock(TransactionTemplate.class);
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        PaymentKafkaEventSupport support = new PaymentKafkaEventSupport(kafka, objectMapper);
        PaymentEventFaults faults = new PaymentEventFaults(false, false);

        OutboxRelay relay = new OutboxRelay(jdbc, tx, support, faults, false);
        relay.publishBatch();
        relay.cleanupPublished();

        verifyNoInteractions(jdbc, tx, kafka);
    }

    @Test
    void contextDoesNotRegisterOutboxRelayWhenEventsRelayIsDebezium() {
        relayContextRunner()
                .withPropertyValues("events.mode=outbox", "events.relay=debezium")
                .run(context -> {
                    assertThat(context).doesNotHaveBean(OutboxRelay.class);
                    assertThat(context).hasSingleBean(OutboxWriter.class);
                });
    }

    @Test
    void contextRegistersOutboxRelayWhenEventsRelayIsPollingOrMissing() {
        relayContextRunner()
                .withPropertyValues("events.mode=outbox", "events.relay=polling")
                .run(context -> assertThat(context).hasSingleBean(OutboxRelay.class));

        relayContextRunner()
                .withPropertyValues("events.mode=outbox")
                .run(context -> assertThat(context).hasSingleBean(OutboxRelay.class));
    }

    @Test
    void contextDoesNotRegisterOutboxRelayWhenEventsModeIsNotOutbox() {
        relayContextRunner()
                .withPropertyValues("events.mode=naive", "events.relay=polling")
                .run(context -> assertThat(context).doesNotHaveBean(OutboxRelay.class));
    }

    private ApplicationContextRunner relayContextRunner() {
        return new ApplicationContextRunner()
                .withBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class))
                .withBean(TransactionTemplate.class, () -> mock(TransactionTemplate.class))
                .withBean(PaymentKafkaEventSupport.class, () -> mock(PaymentKafkaEventSupport.class))
                .withBean(PaymentEventFaults.class, () -> new PaymentEventFaults(false, false))
                .withUserConfiguration(OutboxRelay.class, OutboxWriter.class);
    }
}
