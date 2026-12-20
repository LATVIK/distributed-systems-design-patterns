package com.acme.pay;

import com.acme.pay.ledger.LedgerApi;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "ledger.mode=remote"
)
@Testcontainers
class LedgerRemoteIntegrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final AtomicInteger CAPTURE_STATUS = new AtomicInteger(201);
    private static final List<JsonNode> RECORDED_CAPTURES = new CopyOnWriteArrayList<>();
    private static final List<JsonNode> RECORDED_REFUNDS = new CopyOnWriteArrayList<>();

    private static HttpServer ledgerStubServer;
    private static int ledgerStubPort;

    static {
        try {
            ledgerStubServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            ledgerStubPort = ledgerStubServer.getAddress().getPort();
            ledgerStubServer.createContext("/ledger/captures", exchange -> {
                byte[] requestBytes = exchange.getRequestBody().readAllBytes();
                int status = CAPTURE_STATUS.get();
                if (status >= 200 && status < 300) {
                    RECORDED_CAPTURES.add(OBJECT_MAPPER.readTree(requestBytes));
                }
                byte[] response = "{\"status\":\"RECORDED\"}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", MediaType.APPLICATION_JSON_VALUE);
                exchange.sendResponseHeaders(status, response.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(response);
                }
            });
            ledgerStubServer.createContext("/ledger/refunds", exchange -> {
                byte[] requestBytes = exchange.getRequestBody().readAllBytes();
                RECORDED_REFUNDS.add(OBJECT_MAPPER.readTree(requestBytes));
                byte[] response = "{\"status\":\"RECORDED\"}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", MediaType.APPLICATION_JSON_VALUE);
                exchange.sendResponseHeaders(201, response.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(response);
                }
            });
            ledgerStubServer.createContext("/ledger/merchants", exchange -> {
                String path = exchange.getRequestURI().getPath();
                String merchantId = path.split("/")[3];
                long captured = RECORDED_CAPTURES.stream()
                        .filter(node -> merchantId.equals(node.get("merchantId").asText()))
                        .mapToLong(node -> node.get("amountMinor").asLong())
                        .sum();
                long refunded = RECORDED_REFUNDS.stream()
                        .filter(node -> merchantId.equals(node.get("merchantId").asText()))
                        .mapToLong(node -> node.get("amountMinor").asLong())
                        .sum();
                byte[] response = OBJECT_MAPPER.writeValueAsBytes(
                        Map.of("amountMinor", captured - refunded, "currency", "UAH")
                );
                exchange.getResponseHeaders().add("Content-Type", MediaType.APPLICATION_JSON_VALUE);
                exchange.sendResponseHeaders(200, response.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(response);
                }
            });
            ledgerStubServer.start();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to start ledger stub server", ex);
        }
    }

    @DynamicPropertySource
    static void registerLedgerBaseUrl(DynamicPropertyRegistry registry) {
        registry.add("ledger.base-url", () -> "http://127.0.0.1:" + ledgerStubPort);
    }

    @AfterAll
    static void stopStubServer() {
        if (ledgerStubServer != null) {
            ledgerStubServer.stop(0);
        }
    }

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private LedgerApi ledgerApi;

    @BeforeEach
    void resetStub() {
        CAPTURE_STATUS.set(201);
        RECORDED_CAPTURES.clear();
        RECORDED_REFUNDS.clear();
    }

    @Test
    void remoteLedgerWiringPreservesExternalContractsIncludingBalanceMinorField() {
        assertThat(ledgerApi.getClass().getSimpleName()).isEqualTo("HttpLedgerClient");

        String merchantId = "m-remote-" + UUID.randomUUID();
        UUID explicitPaymentId = UUID.randomUUID();

        ResponseEntity<PaymentBody> createResponse = restTemplate.postForEntity(
                "/api/payments",
                new CreatePaymentPayload(explicitPaymentId, merchantId, 3200L, "UAH", "tok_ok"),
                PaymentBody.class
        );
        assertThat(createResponse.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(createResponse.getBody()).isNotNull();
        assertThat(createResponse.getBody().id()).isEqualTo(explicitPaymentId);
        assertThat(createResponse.getBody().status()).isEqualTo("COMPLETED");
        assertThat(RECORDED_CAPTURES).hasSize(1);
        assertThat(RECORDED_CAPTURES.getFirst().get("paymentId").asText()).isEqualTo(explicitPaymentId.toString());

        ResponseEntity<BalanceBody> balanceResponse = restTemplate.getForEntity(
                "/api/merchants/{id}/balance?currency=UAH",
                BalanceBody.class,
                merchantId
        );
        assertThat(balanceResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(balanceResponse.getBody()).isEqualTo(new BalanceBody(merchantId, "UAH", 3200L));

        ResponseEntity<PaymentBody> refundResponse = restTemplate.postForEntity(
                "/api/payments/{id}/refund",
                null,
                PaymentBody.class,
                explicitPaymentId
        );
        assertThat(refundResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(refundResponse.getBody()).isNotNull();
        assertThat(refundResponse.getBody().status()).isEqualTo("REFUNDED");
        assertThat(RECORDED_REFUNDS).hasSize(1);
    }

    @Test
    void remoteLedger5xxRollsBackPaymentsDb() {
        CAPTURE_STATUS.set(503);
        String merchantId = "m-remote-down-" + UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();

        ResponseEntity<String> response = restTemplate.postForEntity(
                "/api/payments",
                new CreatePaymentPayload(paymentId, merchantId, 1800L, "UAH", "tok_ok"),
                String.class
        );

        assertThat(response.getStatusCode().is5xxServerError()).isTrue();
        assertThat(RECORDED_CAPTURES).isEmpty();

        Long paymentsCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM payments.payments WHERE merchant_id = ?",
                Long.class,
                merchantId
        );
        Long outboxCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM payments.outbox WHERE aggregate_id = ?",
                Long.class,
                paymentId.toString()
        );
        assertThat(paymentsCount).isZero();
        assertThat(outboxCount).isZero();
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
            String cardToken,
            String status,
            String providerRef
    ) {
    }

    private record BalanceBody(
            String merchantId,
            String currency,
            long balanceMinor
    ) {
    }
}
