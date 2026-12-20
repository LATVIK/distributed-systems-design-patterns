package com.acme.pay;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class OutboxAtomicityIT {

    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    static {
        postgres.start();
    }

    private static void registerPostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Nested
    @SpringBootTest(
            webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
            properties = {
                    "ledger.mode=local",
                    "events.mode=outbox",
                    "outbox.relay.enabled=false",
                    "faults.fail-after-outbox=true"
            }
    )
    class FailAfterOutboxEnabled {

        @DynamicPropertySource
        static void datasourceProperties(DynamicPropertyRegistry registry) {
            registerPostgres(registry);
        }

        @Autowired
        private TestRestTemplate restTemplate;

        @Autowired
        private JdbcTemplate jdbcTemplate;

        @Test
        void failureAfterOutboxInsertRollsBackPaymentAndOutboxRow() {
            UUID paymentId = UUID.randomUUID();
            String merchantId = "m-outbox-fail-" + UUID.randomUUID();

            ResponseEntity<String> response = restTemplate.postForEntity(
                    "/api/payments",
                    new CreatePaymentPayload(paymentId, merchantId, 3200L, "UAH", "tok_ok"),
                    String.class
            );

            assertThat(response.getStatusCode().is5xxServerError()).isTrue();

            Long paymentsCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM payments.payments WHERE id = ?",
                    Long.class,
                    paymentId
            );
            Long outboxCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM payments.outbox WHERE aggregate_id = ?",
                    Long.class,
                    paymentId.toString()
            );
            Long ledgerCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM ledger.ledger_entries WHERE payment_id = ?",
                    Long.class,
                    paymentId
            );

            assertThat(paymentsCount).isZero();
            assertThat(outboxCount).isZero();
            assertThat(ledgerCount).isZero();
        }
    }

    @Nested
    @SpringBootTest(
            webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
            properties = {
                    "ledger.mode=local",
                    "events.mode=outbox",
                    "outbox.relay.enabled=false",
                    "faults.fail-after-outbox=false"
            }
    )
    class FailAfterOutboxDisabled {

        @DynamicPropertySource
        static void datasourceProperties(DynamicPropertyRegistry registry) {
            registerPostgres(registry);
        }

        @Autowired
        private TestRestTemplate restTemplate;

        @Autowired
        private JdbcTemplate jdbcTemplate;

        @Autowired
        private ObjectMapper objectMapper;

        @Test
        void successfulPaymentCommitsBothPaymentAndOutboxRowAtomically() throws Exception {
            UUID paymentId = UUID.randomUUID();
            String merchantId = "m-outbox-ok-" + UUID.randomUUID();

            ResponseEntity<PaymentBody> response = restTemplate.postForEntity(
                    "/api/payments",
                    new CreatePaymentPayload(paymentId, merchantId, 4800L, "UAH", "tok_ok"),
                    PaymentBody.class
            );

            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            assertThat(response.getBody()).isNotNull();
            assertThat(response.getBody().id()).isEqualTo(paymentId);
            assertThat(response.getBody().status()).isEqualTo("COMPLETED");

            Long paymentsCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM payments.payments WHERE id = ? AND status = 'COMPLETED'",
                    Long.class,
                    paymentId
            );
            assertThat(paymentsCount).isEqualTo(1L);

            List<Map<String, Object>> outboxRows = jdbcTemplate.queryForList(
                    """
                    SELECT event_id, aggregate_type, aggregate_id, event_type, payload::text AS payload, published_at
                    FROM payments.outbox
                    WHERE aggregate_id = ?
                    """,
                    paymentId.toString()
            );
            assertThat(outboxRows).hasSize(1);

            Map<String, Object> row = outboxRows.getFirst();
            UUID eventId = UUID.fromString(row.get("event_id").toString());
            assertThat(row.get("aggregate_type")).isEqualTo("Payment");
            assertThat(row.get("aggregate_id")).isEqualTo(paymentId.toString());
            assertThat(row.get("event_type")).isEqualTo("PaymentCompleted");
            assertThat(row.get("published_at")).isNull();

            JsonNode payload = objectMapper.readTree(row.get("payload").toString());
            assertThat(payload.get("eventId").asText()).isEqualTo(eventId.toString());
            assertThat(payload.get("eventType").asText()).isEqualTo("PaymentCompleted");
            assertThat(payload.get("paymentId").asText()).isEqualTo(paymentId.toString());
            assertThat(payload.get("merchantId").asText()).isEqualTo(merchantId);
            assertThat(payload.get("amountMinor").asLong()).isEqualTo(4800L);
            assertThat(payload.get("currency").asText()).isEqualTo("UAH");
            assertThat(payload.get("schemaVersion").asInt()).isEqualTo(1);
        }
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
