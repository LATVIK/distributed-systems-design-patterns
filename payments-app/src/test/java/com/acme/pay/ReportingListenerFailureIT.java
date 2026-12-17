package com.acme.pay;

import com.acme.pay.reporting.internal.ReportService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class ReportingListenerFailureIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoSpyBean
    private ReportService reportService;

    @Test
    void reportingListenerExceptionDoesNotRollBackCommittedPayment() throws InterruptedException {
        String merchantId = "m-rep-fail-" + UUID.randomUUID();
        LocalDate todayUtc = LocalDate.now(ZoneOffset.UTC);
        CountDownLatch failureTriggered = new CountDownLatch(1);

        doAnswer(invocation -> {
            failureTriggered.countDown();
            throw new IllegalStateException("Simulated reporting projection failure");
        }).when(reportService).recordPaymentCompleted(any(), any(), any());

        ResponseEntity<PaymentBody> createResponse = restTemplate.postForEntity(
                "/api/payments",
                new CreatePaymentPayload(merchantId, 3700L, "UAH", "tok_ok_rep_fail"),
                PaymentBody.class
        );

        assertThat(createResponse.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        PaymentBody created = createResponse.getBody();
        assertThat(created).isNotNull();
        assertThat(created.status()).isEqualTo("COMPLETED");

        assertThat(failureTriggered.await(5, TimeUnit.SECONDS))
                .as("StatsProjector async listener must have been invoked and thrown an exception")
                .isTrue();

        ResponseEntity<PaymentBody> persisted = restTemplate.getForEntity(
                "/api/payments/{id}",
                PaymentBody.class,
                created.id()
        );
        assertThat(persisted.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(persisted.getBody()).isNotNull();
        assertThat(persisted.getBody().status()).isEqualTo("COMPLETED");

        ResponseEntity<BalanceBody> balance = restTemplate.getForEntity(
                "/api/merchants/{id}/balance?currency=UAH",
                BalanceBody.class,
                merchantId
        );
        assertThat(balance.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(balance.getBody()).isNotNull();
        assertThat(balance.getBody().balanceMinor()).isEqualTo(3700L);

        await().atMost(Duration.ofSeconds(5))
                .pollInterval(Duration.ofMillis(50))
                .untilAsserted(() -> {
                    Long notificationsCount = jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM notifications.notification_log WHERE payment_id = ?",
                            Long.class,
                            created.id()
                    );
                    assertThat(notificationsCount).isEqualTo(1L);
                });

        ResponseEntity<DailyReportBody> report = restTemplate.getForEntity(
                "/api/reports/daily?merchantId={merchantId}&date={date}",
                DailyReportBody.class,
                merchantId,
                todayUtc
        );
        assertThat(report.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(report.getBody()).isNotNull();
        assertThat(report.getBody().paymentsCount()).isZero();
        assertThat(report.getBody().completedAmountMinor()).isZero();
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

    private record BalanceBody(
            String merchantId,
            String currency,
            long balanceMinor
    ) {
    }

    private record DailyReportBody(
            String merchantId,
            LocalDate date,
            long paymentsCount,
            long completedAmountMinor,
            long refundedAmountMinor
    ) {
    }
}
