package com.acme.system;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.testcontainers.containers.ComposeContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.File;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@Testcontainers
class SystemIT {

    @Container
    static final ComposeContainer environment = new ComposeContainer(resolveComposeFile())
            .withLocalCompose(true)
            .withBuild(true)
            .withExposedService(
                    "payments-app",
                    8080,
                    Wait.forHttp("/api/payments/00000000-0000-0000-0000-000000000000")
                            .forPort(8080)
                            .forStatusCode(404)
                            .withStartupTimeout(Duration.ofSeconds(120))
            )
            .withExposedService(
                    "reporting-service",
                    8081,
                    Wait.forHttp("/api/reports/daily?merchantId=warmup")
                            .forPort(8081)
                            .forStatusCode(200)
                            .withStartupTimeout(Duration.ofSeconds(120))
            )
            .withExposedService(
                    "ledger-service",
                    8082,
                    Wait.forHttp("/ledger/merchants/warmup/balance")
                            .forPort(8082)
                            .forStatusCode(200)
                            .withStartupTimeout(Duration.ofSeconds(120))
            );

    private final TestRestTemplate restTemplate = new TestRestTemplate(
            new RestTemplateBuilder().rootUri("http://localhost:8080")
    );

    private static File resolveComposeFile() {
        File fromModuleDir = new File("../docker-compose.yml");
        if (fromModuleDir.exists()) {
            return fromModuleDir;
        }
        return new File("docker-compose.yml");
    }

    @Test
    void tokOkCompletesPaymentAndIncreasesMerchantBalance() {
        String merchantId = "m-happy-" + UUID.randomUUID();
        CreatePaymentPayload request = new CreatePaymentPayload(merchantId, 2500L, "UAH", "tok_ok");

        ResponseEntity<PaymentBody> createResponse = restTemplate.postForEntity(
                "/api/payments",
                request,
                PaymentBody.class
        );

        assertThat(createResponse.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        PaymentBody created = createResponse.getBody();
        assertThat(created).isNotNull();
        assertThat(created.id()).isNotNull();
        assertThat(created.merchantId()).isEqualTo(merchantId);
        assertThat(created.amountMinor()).isEqualTo(2500L);
        assertThat(created.currency()).isEqualTo("UAH");
        assertThat(created.status()).isEqualTo("COMPLETED");
        assertThat(created.providerRef()).isNotBlank();

        ResponseEntity<PaymentBody> getResponse = restTemplate.getForEntity(
                "/api/payments/{id}",
                PaymentBody.class,
                created.id()
        );
        assertThat(getResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(getResponse.getBody()).isNotNull();
        assertThat(getResponse.getBody().id()).isEqualTo(created.id());
        assertThat(getResponse.getBody().status()).isEqualTo("COMPLETED");

        ResponseEntity<BalanceBody> defaultBalanceResponse = restTemplate.getForEntity(
                "/api/merchants/{id}/balance",
                BalanceBody.class,
                merchantId
        );
        assertThat(defaultBalanceResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(defaultBalanceResponse.getBody()).isNotNull();
        assertThat(defaultBalanceResponse.getBody().currency()).isEqualTo("UAH");
        assertThat(defaultBalanceResponse.getBody().balanceMinor()).isEqualTo(2500L);

        BalanceBody balance = fetchBalance(merchantId, "UAH");
        assertThat(balance.balanceMinor()).isEqualTo(2500L);
    }

    @Test
    void tokSlowCompletesPaymentAndIncreasesBalance() {
        String merchantId = "m-slow-" + UUID.randomUUID();
        CreatePaymentPayload request = new CreatePaymentPayload(merchantId, 1500L, "UAH", "tok_slow_it");

        ResponseEntity<PaymentBody> response = restTemplate.postForEntity(
                "/api/payments",
                request,
                PaymentBody.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().status()).isEqualTo("COMPLETED");
        assertThat(response.getBody().providerRef()).startsWith("psp_slow_");
        assertThat(fetchBalance(merchantId, "UAH").balanceMinor()).isEqualTo(1500L);
    }

    @Test
    void tokDeclineReturnsDeclinedWithoutChangingBalance() {
        String merchantId = "m-decline-" + UUID.randomUUID();
        CreatePaymentPayload request = new CreatePaymentPayload(merchantId, 3000L, "UAH", "tok_decline");

        ResponseEntity<PaymentBody> response = restTemplate.postForEntity(
                "/api/payments",
                request,
                PaymentBody.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().status()).isEqualTo("DECLINED");
        assertThat(response.getBody().providerRef()).isNull();
        assertThat(fetchBalance(merchantId, "UAH").balanceMinor()).isZero();
    }

    @Test
    void amountAboveLimitIsFraudRejected() {
        String merchantId = "m-limit-" + UUID.randomUUID();
        CreatePaymentPayload request = new CreatePaymentPayload(merchantId, 1_000_001L, "UAH", "tok_ok_limit");

        ResponseEntity<PaymentBody> response = restTemplate.postForEntity(
                "/api/payments",
                request,
                PaymentBody.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().status()).isEqualTo("FRAUD_REJECTED");
        assertThat(response.getBody().providerRef()).isNull();
        assertThat(fetchBalance(merchantId, "UAH").balanceMinor()).isZero();
    }

    @Test
    void velocityRuleRejectsSixthPaymentWithSameCardTokenInOneMinute() {
        String merchantId = "m-velocity-" + UUID.randomUUID();
        String cardToken = "tok_ok_vel_" + UUID.randomUUID();

        for (int i = 0; i < 5; i++) {
            ResponseEntity<PaymentBody> okResponse = restTemplate.postForEntity(
                    "/api/payments",
                    new CreatePaymentPayload(merchantId, 1000L, "UAH", cardToken),
                    PaymentBody.class
            );
            assertThat(okResponse.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            assertThat(okResponse.getBody()).isNotNull();
            assertThat(okResponse.getBody().status()).isEqualTo("COMPLETED");
        }

        ResponseEntity<PaymentBody> sixthResponse = restTemplate.postForEntity(
                "/api/payments",
                new CreatePaymentPayload(merchantId, 1000L, "UAH", cardToken),
                PaymentBody.class
        );

        assertThat(sixthResponse.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(sixthResponse.getBody()).isNotNull();
        assertThat(sixthResponse.getBody().status()).isEqualTo("FRAUD_REJECTED");
        assertThat(fetchBalance(merchantId, "UAH").balanceMinor()).isEqualTo(5000L);
    }

    @Test
    void tokErrorReturns5xxAndRollsBackTransaction() {
        String merchantId = "m-error-" + UUID.randomUUID();
        CreatePaymentPayload request = new CreatePaymentPayload(merchantId, 4200L, "UAH", "tok_error");

        ResponseEntity<String> errorResponse = restTemplate.postForEntity(
                "/api/payments",
                request,
                String.class
        );

        assertThat(errorResponse.getStatusCode().is5xxServerError()).isTrue();
        assertThat(fetchBalance(merchantId, "UAH").balanceMinor()).isZero();

        LocalDate todayUtc = LocalDate.now(ZoneOffset.UTC);
        await().atMost(Duration.ofSeconds(10))
                .pollInterval(Duration.ofMillis(100))
                .untilAsserted(() -> {
                    DailyReportBody report = fetchDailyReport(merchantId, todayUtc);
                    assertThat(report.paymentsCount()).isZero();
                    assertThat(report.completedAmountMinor()).isZero();
                    assertThat(report.refundedAmountMinor()).isZero();
                });
    }

    @Test
    void refundFromCompletedSucceedsAndRejectsInvalidTransitionsWith409() {
        String merchantId = "m-refund-" + UUID.randomUUID();
        ResponseEntity<PaymentBody> completedResponse = restTemplate.postForEntity(
                "/api/payments",
                new CreatePaymentPayload(merchantId, 5000L, "UAH", "tok_ok_refund"),
                PaymentBody.class
        );
        assertThat(completedResponse.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID completedId = completedResponse.getBody().id();
        assertThat(fetchBalance(merchantId, "UAH").balanceMinor()).isEqualTo(5000L);

        ResponseEntity<PaymentBody> refundResponse = restTemplate.postForEntity(
                "/api/payments/{id}/refund",
                null,
                PaymentBody.class,
                completedId
        );
        assertThat(refundResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(refundResponse.getBody()).isNotNull();
        assertThat(refundResponse.getBody().status()).isEqualTo("REFUNDED");
        assertThat(fetchBalance(merchantId, "UAH").balanceMinor()).isZero();

        ResponseEntity<String> secondRefundResponse = restTemplate.postForEntity(
                "/api/payments/{id}/refund",
                null,
                String.class,
                completedId
        );
        assertThat(secondRefundResponse.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        ResponseEntity<PaymentBody> declinedResponse = restTemplate.postForEntity(
                "/api/payments",
                new CreatePaymentPayload(merchantId, 1200L, "UAH", "tok_decline"),
                PaymentBody.class
        );
        UUID declinedId = declinedResponse.getBody().id();

        ResponseEntity<String> refundDeclinedResponse = restTemplate.postForEntity(
                "/api/payments/{id}/refund",
                null,
                String.class,
                declinedId
        );
        assertThat(refundDeclinedResponse.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        ResponseEntity<String> refundUnknownResponse = restTemplate.postForEntity(
                "/api/payments/{id}/refund",
                null,
                String.class,
                UUID.randomUUID()
        );
        assertThat(refundUnknownResponse.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void getUnknownPaymentReturns404AndInvalidRequestReturns400() {
        ResponseEntity<String> notFoundResponse = restTemplate.getForEntity(
                "/api/payments/{id}",
                String.class,
                UUID.randomUUID()
        );
        assertThat(notFoundResponse.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        ResponseEntity<String> badRequestResponse = restTemplate.postForEntity(
                "/api/payments",
                new CreatePaymentPayload("", -100L, "INVALID", ""),
                String.class
        );
        assertThat(badRequestResponse.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        ResponseEntity<String> unknownEndpointResponse = restTemplate.getForEntity(
                "/api/unknown-endpoint",
                String.class
        );
        assertThat(unknownEndpointResponse.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        ResponseEntity<String> methodNotAllowedResponse = restTemplate.exchange(
                "/api/payments/{id}",
                HttpMethod.DELETE,
                null,
                String.class,
                UUID.randomUUID()
        );
        assertThat(methodNotAllowedResponse.getStatusCode()).isEqualTo(HttpStatus.METHOD_NOT_ALLOWED);

        ResponseEntity<String> invalidCurrencyBalanceResponse = restTemplate.getForEntity(
                "/api/merchants/m-1/balance?currency=invalid",
                String.class
        );
        assertThat(invalidCurrencyBalanceResponse.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void dailyReportReturnsAccurateCompletedAndRefundedStatistics() {
        String merchantId = "m-report-" + UUID.randomUUID();
        LocalDate todayUtc = LocalDate.now(ZoneOffset.UTC);

        ResponseEntity<PaymentBody> p1 = restTemplate.postForEntity(
                "/api/payments",
                new CreatePaymentPayload(merchantId, 3000L, "UAH", "tok_ok_rep_1"),
                PaymentBody.class
        );
        assertThat(p1.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(p1.getBody().status()).isEqualTo("COMPLETED");

        ResponseEntity<PaymentBody> p2 = restTemplate.postForEntity(
                "/api/payments",
                new CreatePaymentPayload(merchantId, 4500L, "UAH", "tok_ok_rep_2"),
                PaymentBody.class
        );
        assertThat(p2.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(p2.getBody().status()).isEqualTo("COMPLETED");

        ResponseEntity<PaymentBody> declined = restTemplate.postForEntity(
                "/api/payments",
                new CreatePaymentPayload(merchantId, 999L, "UAH", "tok_decline"),
                PaymentBody.class
        );
        assertThat(declined.getBody().status()).isEqualTo("DECLINED");

        ResponseEntity<PaymentBody> fraud = restTemplate.postForEntity(
                "/api/payments",
                new CreatePaymentPayload(merchantId, 1_500_000L, "UAH", "tok_ok_rep_3"),
                PaymentBody.class
        );
        assertThat(fraud.getBody().status()).isEqualTo("FRAUD_REJECTED");

        ResponseEntity<PaymentBody> refundP1 = restTemplate.postForEntity(
                "/api/payments/{id}/refund",
                null,
                PaymentBody.class,
                p1.getBody().id()
        );
        assertThat(refundP1.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(refundP1.getBody().status()).isEqualTo("REFUNDED");

        assertThat(fetchBalance(merchantId, "UAH").balanceMinor()).isEqualTo(4500L);

        await().atMost(Duration.ofSeconds(10))
                .pollInterval(Duration.ofMillis(100))
                .untilAsserted(() -> {
                    DailyReportBody report = fetchDailyReport(merchantId, todayUtc);
                    assertThat(report.merchantId()).isEqualTo(merchantId);
                    assertThat(report.date()).isEqualTo(todayUtc);
                    assertThat(report.paymentsCount()).isEqualTo(2L);
                    assertThat(report.completedAmountMinor()).isEqualTo(7500L);
                    assertThat(report.refundedAmountMinor()).isEqualTo(3000L);
                });
    }

    private BalanceBody fetchBalance(String merchantId, String currency) {
        ResponseEntity<BalanceBody> response = restTemplate.getForEntity(
                "/api/merchants/{id}/balance?currency={currency}",
                BalanceBody.class,
                merchantId,
                currency
        );
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        return response.getBody();
    }

    private DailyReportBody fetchDailyReport(String merchantId, LocalDate date) {
        ResponseEntity<DailyReportBody> response = restTemplate.getForEntity(
                "/api/reports/daily?merchantId={merchantId}&date={date}",
                DailyReportBody.class,
                merchantId,
                date
        );
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        return response.getBody();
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
