package com.acme.ledger;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class LedgerIdempotencyIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void sequentialCaptureAndRefundReplaysReturn200WithoutDuplicatesAndConflictsReturn409() {
        String merchantId = "m-idem-seq-" + UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();
        LedgerEntryRequest captureRequest = new LedgerEntryRequest(paymentId, merchantId, 4500L, "UAH");

        ResponseEntity<LedgerOperationResponse> firstCapture = restTemplate.postForEntity(
                "/ledger/captures", captureRequest, LedgerOperationResponse.class
        );
        assertThat(firstCapture.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(firstCapture.getBody()).isEqualTo(
                new LedgerOperationResponse(paymentId, merchantId, "CAPTURE", 4500L, "UAH", "RECORDED")
        );

        ResponseEntity<LedgerOperationResponse> replayCapture = restTemplate.postForEntity(
                "/ledger/captures", captureRequest, LedgerOperationResponse.class
        );
        assertThat(replayCapture.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(replayCapture.getBody()).isEqualTo(firstCapture.getBody());

        ResponseEntity<String> conflictingAmountCapture = restTemplate.postForEntity(
                "/ledger/captures",
                new LedgerEntryRequest(paymentId, merchantId, 9999L, "UAH"),
                String.class
        );
        assertThat(conflictingAmountCapture.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        ResponseEntity<String> conflictingCurrencyCapture = restTemplate.postForEntity(
                "/ledger/captures",
                new LedgerEntryRequest(paymentId, merchantId, 4500L, "USD"),
                String.class
        );
        assertThat(conflictingCurrencyCapture.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        ResponseEntity<String> conflictingMerchantCapture = restTemplate.postForEntity(
                "/ledger/captures",
                new LedgerEntryRequest(paymentId, "other-merchant", 4500L, "UAH"),
                String.class
        );
        assertThat(conflictingMerchantCapture.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        assertThat(countEntries(paymentId, "CAPTURE")).isEqualTo(2L);
        assertThat(fetchBalance(merchantId, "UAH")).isEqualTo(4500L);

        LedgerEntryRequest refundRequest = new LedgerEntryRequest(paymentId, merchantId, 4500L, "UAH");
        ResponseEntity<LedgerOperationResponse> firstRefund = restTemplate.postForEntity(
                "/ledger/refunds", refundRequest, LedgerOperationResponse.class
        );
        assertThat(firstRefund.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(firstRefund.getBody()).isEqualTo(
                new LedgerOperationResponse(paymentId, merchantId, "REFUND", 4500L, "UAH", "RECORDED")
        );

        ResponseEntity<LedgerOperationResponse> replayRefund = restTemplate.postForEntity(
                "/ledger/refunds", refundRequest, LedgerOperationResponse.class
        );
        assertThat(replayRefund.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(replayRefund.getBody()).isEqualTo(firstRefund.getBody());

        ResponseEntity<String> conflictingRefund = restTemplate.postForEntity(
                "/ledger/refunds",
                new LedgerEntryRequest(paymentId, merchantId, 1200L, "UAH"),
                String.class
        );
        assertThat(conflictingRefund.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        assertThat(countEntries(paymentId, "REFUND")).isEqualTo(2L);
        assertThat(countTotalEntries(paymentId)).isEqualTo(4L);
        assertThat(fetchBalance(merchantId, "UAH")).isZero();
    }

    @Test
    void concurrentIdenticalCapturesProduceExactlyTwoEntriesWithoutServerErrors() throws Exception {
        String merchantId = "m-idem-conc-" + UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();
        LedgerEntryRequest request = new LedgerEntryRequest(paymentId, merchantId, 5200L, "UAH");

        int threads = 4;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ResponseEntity<LedgerOperationResponse>>> futures = new ArrayList<>();

        try (ExecutorService executor = Executors.newFixedThreadPool(threads)) {
            for (int i = 0; i < threads; i++) {
                Callable<ResponseEntity<LedgerOperationResponse>> task = () -> {
                    ready.countDown();
                    assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                    return restTemplate.postForEntity(
                            "/ledger/captures",
                            request,
                            LedgerOperationResponse.class
                    );
                };
                futures.add(executor.submit(task));
            }

            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<HttpStatus> statuses = new ArrayList<>();
            for (Future<ResponseEntity<LedgerOperationResponse>> future : futures) {
                ResponseEntity<LedgerOperationResponse> response = future.get(15, TimeUnit.SECONDS);
                statuses.add(HttpStatus.valueOf(response.getStatusCode().value()));
                assertThat(response.getBody()).isEqualTo(
                        new LedgerOperationResponse(paymentId, merchantId, "CAPTURE", 5200L, "UAH", "RECORDED")
                );
            }

            assertThat(statuses).containsExactlyInAnyOrder(
                    HttpStatus.CREATED,
                    HttpStatus.OK,
                    HttpStatus.OK,
                    HttpStatus.OK
            );
        }

        assertThat(countEntries(paymentId, "CAPTURE")).isEqualTo(2L);
        assertThat(fetchBalance(merchantId, "UAH")).isEqualTo(5200L);
    }

    private long countEntries(UUID paymentId, String operation) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM ledger_entries WHERE payment_id = ? AND operation = ?",
                Long.class,
                paymentId,
                operation
        );
        return count != null ? count : 0L;
    }

    private long countTotalEntries(UUID paymentId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM ledger_entries WHERE payment_id = ?",
                Long.class,
                paymentId
        );
        return count != null ? count : 0L;
    }

    private long fetchBalance(String merchantId, String currency) {
        ResponseEntity<LedgerBalanceResponse> response = restTemplate.getForEntity(
                "/ledger/merchants/{merchantId}/balance?currency={currency}",
                LedgerBalanceResponse.class,
                merchantId,
                currency
        );
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        return response.getBody().amountMinor();
    }
}
