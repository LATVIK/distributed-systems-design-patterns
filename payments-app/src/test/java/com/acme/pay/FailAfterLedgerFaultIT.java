package com.acme.pay;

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
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "ledger.mode=remote",
                "faults.fail-after-ledger=true"
        }
)
@Testcontainers
class FailAfterLedgerFaultIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final List<JsonNode> RECORDED_CAPTURES = new CopyOnWriteArrayList<>();

    private static HttpServer ledgerStubServer;
    private static int ledgerStubPort;

    static {
        try {
            ledgerStubServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            ledgerStubPort = ledgerStubServer.getAddress().getPort();
            ledgerStubServer.createContext("/ledger/captures", exchange -> {
                byte[] requestBytes = exchange.getRequestBody().readAllBytes();
                RECORDED_CAPTURES.add(OBJECT_MAPPER.readTree(requestBytes));
                byte[] response = "{\"status\":\"RECORDED\"}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", MediaType.APPLICATION_JSON_VALUE);
                exchange.sendResponseHeaders(201, response.length);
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

    @BeforeEach
    void reset() {
        RECORDED_CAPTURES.clear();
    }

    @Test
    void failAfterLedgerRollsBackPaymentsDbEvenThoughRemoteLedgerAlreadyCommitted() {
        String merchantId = "m-fault-" + UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();

        ResponseEntity<String> response = restTemplate.postForEntity(
                "/api/payments",
                new CreatePaymentPayload(paymentId, merchantId, 4100L, "UAH", "tok_ok"),
                String.class
        );

        assertThat(response.getStatusCode().is5xxServerError()).isTrue();
        assertThat(RECORDED_CAPTURES).hasSize(1);
        assertThat(RECORDED_CAPTURES.getFirst().get("paymentId").asText()).isEqualTo(paymentId.toString());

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
}
