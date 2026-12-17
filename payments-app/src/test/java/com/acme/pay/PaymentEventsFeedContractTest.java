package com.acme.pay;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.skyscreamer.jsonassert.Customization;
import org.skyscreamer.jsonassert.JSONAssert;
import org.skyscreamer.jsonassert.JSONCompareMode;
import org.skyscreamer.jsonassert.comparator.CustomComparator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "ledger.mode=local"
)
@Testcontainers
class PaymentEventsFeedContractTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void completedAndRefundedPaymentsAppearInFeedAfterSafetyLagMatchingPublishedContracts() throws Exception {
        String merchantId = "m-feed-" + UUID.randomUUID();

        ResponseEntity<PaymentBody> declinedResponse = restTemplate.postForEntity(
                "/api/payments",
                new CreatePaymentPayload(merchantId, 1200L, "UAH", "tok_decline"),
                PaymentBody.class
        );
        assertThat(declinedResponse.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(declinedResponse.getBody()).isNotNull();
        UUID declinedPaymentId = declinedResponse.getBody().id();

        Instant beforeCreate = Instant.now();
        ResponseEntity<PaymentBody> createResponse = restTemplate.postForEntity(
                "/api/payments",
                new CreatePaymentPayload(merchantId, 2500L, "UAH", "tok_ok"),
                PaymentBody.class
        );
        assertThat(createResponse.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        PaymentBody created = createResponse.getBody();
        assertThat(created).isNotNull();
        assertThat(created.status()).isEqualTo("COMPLETED");
        UUID paymentId = created.id();

        // While within the default 2s safety lag, the freshly committed event must not be visible yet.
        ResponseEntity<String> immediateFeedResponse = restTemplate.getForEntity(
                "/internal/feed/payment-events?after=0&limit=100",
                String.class
        );
        assertThat(immediateFeedResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        if (Duration.between(beforeCreate, Instant.now()).compareTo(Duration.ofMillis(1500)) < 0) {
            List<JsonNode> immediateEvents = filterByPaymentId(
                    objectMapper.readTree(immediateFeedResponse.getBody()),
                    paymentId
            );
            assertThat(immediateEvents).isEmpty();
        }

        ResponseEntity<PaymentBody> refundResponse = restTemplate.postForEntity(
                "/api/payments/{id}/refund",
                null,
                PaymentBody.class,
                paymentId
        );
        assertThat(refundResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(refundResponse.getBody()).isNotNull();
        assertThat(refundResponse.getBody().status()).isEqualTo("REFUNDED");

        ResponseEntity<String> invalidAfterResponse = restTemplate.getForEntity(
                "/internal/feed/payment-events?after=-1&limit=10",
                String.class
        );
        assertThat(invalidAfterResponse.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        List<JsonNode> paymentEvents = new ArrayList<>();
        await().atMost(Duration.ofSeconds(6))
                .pollInterval(Duration.ofMillis(100))
                .untilAsserted(() -> {
                    ResponseEntity<String> feedResponse = restTemplate.getForEntity(
                            "/internal/feed/payment-events?after=0&limit=100",
                            String.class
                    );
                    assertThat(feedResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
                    JsonNode root = objectMapper.readTree(feedResponse.getBody());
                    assertThat(root.isArray()).isTrue();

                    assertThat(filterByPaymentId(root, declinedPaymentId)).isEmpty();

                    List<JsonNode> matched = filterByPaymentId(root, paymentId);
                    assertThat(matched).hasSize(2);

                    paymentEvents.clear();
                    paymentEvents.addAll(matched);
                });

        JsonNode completedActual = paymentEvents.get(0);
        JsonNode refundedActual = paymentEvents.get(1);

        long completedId = completedActual.get("id").asLong();
        long refundedId = refundedActual.get("id").asLong();
        assertThat(refundedId).isGreaterThan(completedId);

        String completedContract = readContract("v1-payment-completed.json");
        String refundedContract = readContract("v1-payment-refunded.json");

        CustomComparator contractComparator = new CustomComparator(
                JSONCompareMode.STRICT,
                new Customization("id", (actual, expected) -> actual instanceof Number n && n.longValue() > 0),
                new Customization("eventId", (actual, expected) -> isValidUuid(actual)),
                new Customization("paymentId", (actual, expected) -> paymentId.toString().equals(actual)),
                new Customization("merchantId", (actual, expected) -> merchantId.equals(actual)),
                new Customization("occurredAt", (actual, expected) -> isValidInstant(actual))
        );

        JSONAssert.assertEquals(completedContract, objectMapper.writeValueAsString(completedActual), contractComparator);
        JSONAssert.assertEquals(refundedContract, objectMapper.writeValueAsString(refundedActual), contractComparator);

        // Verify cursor pagination (?after=<completedId>&limit=1) returns only the refunded event next.
        ResponseEntity<String> pagedResponse = restTemplate.getForEntity(
                "/internal/feed/payment-events?after={after}&limit=1",
                String.class,
                completedId
        );
        assertThat(pagedResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode pagedArray = objectMapper.readTree(pagedResponse.getBody());
        assertThat(pagedArray.isArray()).isTrue();
        assertThat(pagedArray).hasSize(1);
        assertThat(pagedArray.get(0).get("id").asLong()).isEqualTo(refundedId);
        assertThat(pagedArray.get(0).get("eventType").asText()).isEqualTo("PaymentRefunded");
    }

    private static List<JsonNode> filterByPaymentId(JsonNode arrayNode, UUID paymentId) {
        List<JsonNode> matched = new ArrayList<>();
        String target = paymentId.toString();
        for (JsonNode node : arrayNode) {
            if (target.equals(node.path("paymentId").asText())) {
                matched.add(node);
            }
        }
        return matched;
    }

    private static String readContract(String fileName) throws IOException {
        Path fromModule = Path.of("..", "contracts", "payment-events", fileName);
        if (Files.exists(fromModule)) {
            return Files.readString(fromModule);
        }
        Path fromRoot = Path.of("contracts", "payment-events", fileName);
        return Files.readString(fromRoot);
    }

    private static boolean isValidUuid(Object value) {
        if (!(value instanceof String str)) {
            return false;
        }
        try {
            UUID.fromString(str);
            return true;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static boolean isValidInstant(Object value) {
        if (!(value instanceof String str)) {
            return false;
        }
        try {
            Instant.parse(str);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    private record CreatePaymentPayload(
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
            String cardToken,
            String status,
            String providerRef,
            Instant createdAt,
            Instant updatedAt
    ) {
    }
}
