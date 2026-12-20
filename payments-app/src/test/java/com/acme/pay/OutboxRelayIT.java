package com.acme.pay;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "ledger.mode=local",
                "events.mode=outbox",
                "outbox.poll-interval-ms=100",
                "spring.kafka.admin.auto-create=true"
        }
)
@Testcontainers
class OutboxRelayIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    static KafkaContainer kafka = new KafkaContainer(DockerImageName.parse("apache/kafka:4.0.0"))
            .withCreateContainerCmdModifier(cmd -> cmd.withUser("0:0"));

    @DynamicPropertySource
    static void kafkaProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", kafka::getBootstrapServers);
    }

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void outboxRelayPublishesCompletedPaymentEventToKafkaAndMarksPublishedAt() throws Exception {
        UUID paymentId = UUID.randomUUID();
        String merchantId = "m-relay-" + UUID.randomUUID();

        ResponseEntity<PaymentBody> response = restTemplate.postForEntity(
                "/api/payments",
                new CreatePaymentPayload(paymentId, merchantId, 7500L, "UAH", "tok_ok"),
                PaymentBody.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().id()).isEqualTo(paymentId);
        assertThat(response.getBody().status()).isEqualTo("COMPLETED");

        await().atMost(Duration.ofSeconds(10))
                .pollInterval(Duration.ofMillis(100))
                .untilAsserted(() -> {
                    List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                            "SELECT event_id, published_at FROM payments.outbox WHERE aggregate_id = ?",
                            paymentId.toString()
                    );
                    assertThat(rows).hasSize(1);
                    assertThat(rows.getFirst().get("published_at")).isNotNull();
                });

        UUID outboxEventId = jdbcTemplate.queryForObject(
                "SELECT event_id FROM payments.outbox WHERE aggregate_id = ?",
                UUID.class,
                paymentId.toString()
        );
        assertThat(outboxEventId).isNotNull();

        List<ConsumerRecord<String, String>> matchedRecords = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = createConsumer()) {
            consumer.subscribe(List.of("payments.events"));
            await().atMost(Duration.ofSeconds(10))
                    .pollInterval(Duration.ofMillis(100))
                    .untilAsserted(() -> {
                        ConsumerRecords<String, String> polled = consumer.poll(Duration.ofMillis(200));
                        for (ConsumerRecord<String, String> record : polled) {
                            if (paymentId.toString().equals(record.key())) {
                                matchedRecords.add(record);
                            }
                        }
                        assertThat(matchedRecords).hasSize(1);
                    });

            // Confirm no duplicate messages were published for the same payment.
            ConsumerRecords<String, String> extra = consumer.poll(Duration.ofMillis(500));
            for (ConsumerRecord<String, String> record : extra) {
                if (paymentId.toString().equals(record.key())) {
                    matchedRecords.add(record);
                }
            }
            assertThat(matchedRecords).hasSize(1);
        }

        ConsumerRecord<String, String> record = matchedRecords.getFirst();
        assertThat(record.key()).isEqualTo(paymentId.toString());

        String eventIdHeader = new String(
                record.headers().lastHeader("event_id").value(),
                StandardCharsets.UTF_8
        );
        String eventTypeHeader = new String(
                record.headers().lastHeader("event_type").value(),
                StandardCharsets.UTF_8
        );
        assertThat(eventIdHeader).isEqualTo(outboxEventId.toString());
        assertThat(eventTypeHeader).isEqualTo("PaymentCompleted");

        JsonNode json = objectMapper.readTree(record.value());
        assertThat(json.get("eventId").asText()).isEqualTo(outboxEventId.toString());
        assertThat(json.get("eventType").asText()).isEqualTo("PaymentCompleted");
        assertThat(json.get("paymentId").asText()).isEqualTo(paymentId.toString());
        assertThat(json.get("merchantId").asText()).isEqualTo(merchantId);
        assertThat(json.get("amountMinor").asLong()).isEqualTo(7500L);
        assertThat(json.get("currency").asText()).isEqualTo("UAH");
        assertThat(Instant.parse(json.get("occurredAt").asText())).isNotNull();
        assertThat(json.get("schemaVersion").asInt()).isEqualTo(1);
    }

    private KafkaConsumer<String, String> createConsumer() {
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "outbox-relay-it-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        return new KafkaConsumer<>(props);
    }

    private record CreatePaymentPayload(
            UUID paymentId,
            String merchantId,
            Long amountMinor,
            String currency,
            String cardToken
    ) {
    }

    private record PaymentBody(
            UUID id,
            String merchantId,
            long amountMinor,
            String currency,
            String status
    ) {
    }
}
