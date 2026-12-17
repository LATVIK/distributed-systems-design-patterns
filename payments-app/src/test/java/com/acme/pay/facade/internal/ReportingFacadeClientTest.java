package com.acme.pay.facade.internal;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class ReportingFacadeClientTest {

    @Test
    void returns503ReportingUnavailableWhenReportingServiceIsUnreachable() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }

        ReportingFacadeClient client = new ReportingFacadeClient(
                RestClient.builder(),
                "http://127.0.0.1:" + closedPort,
                Duration.ofMillis(500),
                Duration.ofMillis(500)
        );

        ResponseEntity<?> response = client.forwardGet("/api/reports/daily", "merchantId=m-down");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(response.getBody()).isInstanceOf(ReportingFacadeErrorResponse.class);
        ReportingFacadeErrorResponse body = (ReportingFacadeErrorResponse) response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.status()).isEqualTo(503);
        assertThat(body.code()).isEqualTo("REPORTING_UNAVAILABLE");
        assertThat(body.message()).contains("unavailable");
    }

    @Test
    void returns503ReportingUnavailableWhenReportingServiceTimesOut() throws IOException {
        HttpServer slowServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = slowServer.getAddress().getPort();
        slowServer.createContext("/api/reports", exchange -> {
            try {
                Thread.sleep(600);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        slowServer.start();

        try {
            ReportingFacadeClient client = new ReportingFacadeClient(
                    RestClient.builder(),
                    "http://127.0.0.1:" + port,
                    Duration.ofMillis(500),
                    Duration.ofMillis(150)
            );

            ResponseEntity<?> response = client.forwardGet("/api/reports/daily", "merchantId=m-slow");

            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(response.getBody()).isInstanceOf(ReportingFacadeErrorResponse.class);
            ReportingFacadeErrorResponse body = (ReportingFacadeErrorResponse) response.getBody();
            assertThat(body).isNotNull();
            assertThat(body.code()).isEqualTo("REPORTING_UNAVAILABLE");
        } finally {
            slowServer.stop(0);
        }
    }
}
