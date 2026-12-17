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
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class ReportingFacadeIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final AtomicReference<StubResponse> STUB_RESPONSE = new AtomicReference<>();
    private static final AtomicReference<String> LAST_REQUEST_URI = new AtomicReference<>();

    private static HttpServer server;
    private static int serverPort;

    static {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            serverPort = server.getAddress().getPort();
            server.createContext("/api/reports", exchange -> {
                LAST_REQUEST_URI.set(exchange.getRequestURI().toString());
                StubResponse response = STUB_RESPONSE.get();
                byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", response.contentType());
                exchange.sendResponseHeaders(response.status(), bytes.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            });
            server.start();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to start stub reporting-service HTTP server", ex);
        }
    }

    @DynamicPropertySource
    static void registerReportingBaseUrl(DynamicPropertyRegistry registry) {
        registry.add("reporting.base-url", () -> "http://127.0.0.1:" + serverPort);
        registry.add("reporting.connect-timeout", () -> "1s");
        registry.add("reporting.read-timeout", () -> "2s");
    }

    @AfterAll
    static void stopStubServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void resetStub() {
        LAST_REQUEST_URI.set(null);
        STUB_RESPONSE.set(new StubResponse(200, MediaType.APPLICATION_JSON_VALUE, "{}"));
    }

    @Test
    void forwardsDailyReportQueryAndPreserves200JsonResponse() throws Exception {
        String upstreamBody = """
                {
                  "merchantId": "m-facade",
                  "date": "2026-12-17",
                  "paymentsCount": 3,
                  "completedAmountMinor": 9500,
                  "refundedAmountMinor": 1500
                }
                """;
        STUB_RESPONSE.set(new StubResponse(200, MediaType.APPLICATION_JSON_VALUE, upstreamBody));

        ResponseEntity<String> response = restTemplate.getForEntity(
                "/api/reports/daily?merchantId=m-facade&date=2026-12-17",
                String.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getContentType()).isNotNull();
        assertThat(response.getHeaders().getContentType().isCompatibleWith(MediaType.APPLICATION_JSON)).isTrue();
        assertThat(LAST_REQUEST_URI.get()).isEqualTo("/api/reports/daily?merchantId=m-facade&date=2026-12-17");

        JsonNode json = objectMapper.readTree(response.getBody());
        assertThat(json.get("merchantId").asText()).isEqualTo("m-facade");
        assertThat(json.get("date").asText()).isEqualTo("2026-12-17");
        assertThat(json.get("paymentsCount").asLong()).isEqualTo(3L);
        assertThat(json.get("completedAmountMinor").asLong()).isEqualTo(9500L);
        assertThat(json.get("refundedAmountMinor").asLong()).isEqualTo(1500L);
    }

    @Test
    void forwardsDailyReportWithoutOptionalDateParam() {
        String upstreamBody = """
                {"merchantId":"m-no-date","date":"2026-12-18","paymentsCount":0,"completedAmountMinor":0,"refundedAmountMinor":0}
                """.strip();
        STUB_RESPONSE.set(new StubResponse(200, MediaType.APPLICATION_JSON_VALUE, upstreamBody));

        ResponseEntity<String> response = restTemplate.getForEntity(
                "/api/reports/daily?merchantId=m-no-date",
                String.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(LAST_REQUEST_URI.get()).isEqualTo("/api/reports/daily?merchantId=m-no-date");
        assertThat(response.getBody()).isEqualTo(upstreamBody);
    }

    @Test
    void forwardsUpstream400ValidationErrorWithoutConvertingTo503() throws Exception {
        String problemJson = """
                {
                  "type": "about:blank",
                  "title": "Bad Request",
                  "status": 400,
                  "detail": "getDailyReport.merchantId: merchantId must not be blank",
                  "instance": "/api/reports/daily"
                }
                """;
        STUB_RESPONSE.set(new StubResponse(400, MediaType.APPLICATION_PROBLEM_JSON_VALUE, problemJson));

        ResponseEntity<String> response = restTemplate.getForEntity(
                "/api/reports/daily?merchantId=%20%20%20",
                String.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getHeaders().getContentType()).isNotNull();
        assertThat(response.getHeaders().getContentType().isCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)).isTrue();
        JsonNode json = objectMapper.readTree(response.getBody());
        assertThat(json.get("status").asInt()).isEqualTo(400);
        assertThat(json.get("detail").asText()).contains("merchantId must not be blank");
    }

    @Test
    void translatesUpstream5xxInto503ReportingUnavailable() throws Exception {
        STUB_RESPONSE.set(new StubResponse(500, MediaType.APPLICATION_JSON_VALUE, "{\"error\":\"boom\"}"));

        ResponseEntity<String> response = restTemplate.getForEntity(
                "/api/reports/daily?merchantId=m-500&date=2026-12-17",
                String.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getHeaders().getContentType()).isNotNull();
        assertThat(response.getHeaders().getContentType().isCompatibleWith(MediaType.APPLICATION_JSON)).isTrue();

        JsonNode json = objectMapper.readTree(response.getBody());
        assertThat(json.get("status").asInt()).isEqualTo(503);
        assertThat(json.get("error").asText()).isEqualTo("Service Unavailable");
        assertThat(json.get("code").asText()).isEqualTo("REPORTING_UNAVAILABLE");
        assertThat(json.get("message").asText()).contains("unavailable");
    }

    @Test
    void rejectsNonGetRequestsWith405() {
        ResponseEntity<String> response = restTemplate.postForEntity(
                "/api/reports/daily?merchantId=m-1",
                null,
                String.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.METHOD_NOT_ALLOWED);
    }

    private record StubResponse(int status, String contentType, String body) {
    }
}
