package com.acme.pay.ledger.internal;

import com.acme.pay.shared.MerchantId;
import com.acme.pay.shared.Money;
import com.acme.pay.shared.PaymentId;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HttpLedgerClientTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void sendsCaptureRefundAndTranslatesAmountMinorBalanceResponse() throws Exception {
        AtomicReference<String> lastMethod = new AtomicReference<>();
        AtomicReference<String> lastPathAndQuery = new AtomicReference<>();
        AtomicReference<String> lastBody = new AtomicReference<>();
        AtomicInteger captureStatus = new AtomicInteger(201);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ledger", exchange -> {
            lastMethod.set(exchange.getRequestMethod());
            lastPathAndQuery.set(exchange.getRequestURI().toString());
            lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));

            String path = exchange.getRequestURI().getPath();
            byte[] responseBytes;
            int status;
            if (path.equals("/ledger/captures")) {
                status = captureStatus.get();
                responseBytes = """
                        {"paymentId":"11111111-1111-1111-1111-111111111111","merchantId":"m-1","operation":"CAPTURE","amountMinor":2500,"currency":"UAH","status":"RECORDED"}
                        """.getBytes(StandardCharsets.UTF_8);
            } else if (path.equals("/ledger/refunds")) {
                status = 201;
                responseBytes = """
                        {"paymentId":"11111111-1111-1111-1111-111111111111","merchantId":"m-1","operation":"REFUND","amountMinor":2500,"currency":"UAH","status":"RECORDED"}
                        """.getBytes(StandardCharsets.UTF_8);
            } else {
                status = 200;
                responseBytes = """
                        {"amountMinor":7500,"currency":"UAH"}
                        """.getBytes(StandardCharsets.UTF_8);
            }
            exchange.getResponseHeaders().add("Content-Type", MediaType.APPLICATION_JSON_VALUE);
            exchange.sendResponseHeaders(status, responseBytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(responseBytes);
            }
        });
        server.start();

        try {
            int port = server.getAddress().getPort();
            HttpLedgerClient client = new HttpLedgerClient(
                    RestClient.builder().baseUrl("http://127.0.0.1:" + port).build()
            );

            UUID paymentId = UUID.fromString("11111111-1111-1111-1111-111111111111");
            client.recordCapture(PaymentId.of(paymentId), MerchantId.of("m-1"), Money.of(2500L, "UAH"));

            assertThat(lastMethod.get()).isEqualTo("POST");
            assertThat(lastPathAndQuery.get()).isEqualTo("/ledger/captures");
            JsonNode captureJson = objectMapper.readTree(lastBody.get());
            assertThat(captureJson.get("paymentId").asText()).isEqualTo(paymentId.toString());
            assertThat(captureJson.get("merchantId").asText()).isEqualTo("m-1");
            assertThat(captureJson.get("amountMinor").asLong()).isEqualTo(2500L);
            assertThat(captureJson.get("currency").asText()).isEqualTo("UAH");

            // Idempotent replay returning 200 OK must also succeed cleanly.
            captureStatus.set(200);
            client.recordCapture(PaymentId.of(paymentId), MerchantId.of("m-1"), Money.of(2500L, "UAH"));

            client.recordRefund(PaymentId.of(paymentId), MerchantId.of("m-1"), Money.of(2500L, "UAH"));
            assertThat(lastMethod.get()).isEqualTo("POST");
            assertThat(lastPathAndQuery.get()).isEqualTo("/ledger/refunds");

            Money balance = client.balance(MerchantId.of("m-1"), "UAH");
            assertThat(lastMethod.get()).isEqualTo("GET");
            assertThat(lastPathAndQuery.get()).isEqualTo("/ledger/merchants/m-1/balance?currency=UAH");
            assertThat(balance).isEqualTo(Money.of(7500L, "UAH"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void propagatesHttpErrorsAndConnectionFailures() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ledger/captures", exchange -> {
            byte[] body = "{\"detail\":\"conflict\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", MediaType.APPLICATION_JSON_VALUE);
            exchange.sendResponseHeaders(409, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.createContext("/ledger/refunds", exchange -> {
            byte[] body = "{\"detail\":\"boom\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", MediaType.APPLICATION_JSON_VALUE);
            exchange.sendResponseHeaders(500, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();

        try {
            int port = server.getAddress().getPort();
            HttpLedgerClient client = new HttpLedgerClient(
                    RestClient.builder().baseUrl("http://127.0.0.1:" + port).build()
            );

            assertThatThrownBy(() -> client.recordCapture(
                    PaymentId.newId(), MerchantId.of("m-1"), Money.of(1000L, "UAH")
            )).isInstanceOf(HttpClientErrorException.Conflict.class);

            assertThatThrownBy(() -> client.recordRefund(
                    PaymentId.newId(), MerchantId.of("m-1"), Money.of(1000L, "UAH")
            )).isInstanceOf(HttpServerErrorException.InternalServerError.class);
        } finally {
            server.stop(0);
        }

        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        HttpLedgerClient unreachableClient = new HttpLedgerClient(
                RestClient.builder().baseUrl("http://127.0.0.1:" + closedPort).build()
        );
        assertThatThrownBy(() -> unreachableClient.recordCapture(
                PaymentId.newId(), MerchantId.of("m-1"), Money.of(1000L, "UAH")
        )).isInstanceOf(ResourceAccessException.class);
    }
}
