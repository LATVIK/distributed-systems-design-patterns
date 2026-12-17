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

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class LedgerServiceApplicationTests {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TestRestTemplate restTemplate;

    @Test
    void contextLoadsAndFlywayInitializesPublicLedgerEntriesTable() {
        List<String> tables = jdbcTemplate.queryForList(
                """
                SELECT table_name
                FROM information_schema.tables
                WHERE table_type = 'BASE TABLE'
                  AND table_schema = 'public'
                  AND table_name = 'ledger_entries'
                """,
                String.class
        );
        assertThat(tables).containsExactly("ledger_entries");
    }

    @Test
    void capturesRefundsBalanceAndValidationWorkOverHttp() {
        String merchantId = "m-c1-" + UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();

        ResponseEntity<LedgerBalanceResponse> emptyBalance = restTemplate.getForEntity(
                "/ledger/merchants/{merchantId}/balance",
                LedgerBalanceResponse.class,
                merchantId
        );
        assertThat(emptyBalance.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(emptyBalance.getBody()).isEqualTo(new LedgerBalanceResponse(0L, "UAH"));

        ResponseEntity<LedgerOperationResponse> captureResponse = restTemplate.postForEntity(
                "/ledger/captures",
                new LedgerEntryRequest(paymentId, merchantId, 3500L, "UAH"),
                LedgerOperationResponse.class
        );
        assertThat(captureResponse.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(captureResponse.getBody()).isEqualTo(
                new LedgerOperationResponse(paymentId, merchantId, "CAPTURE", 3500L, "UAH", "RECORDED")
        );

        ResponseEntity<LedgerBalanceResponse> balanceAfterCapture = restTemplate.getForEntity(
                "/ledger/merchants/{merchantId}/balance?currency=UAH",
                LedgerBalanceResponse.class,
                merchantId
        );
        assertThat(balanceAfterCapture.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(balanceAfterCapture.getBody()).isEqualTo(new LedgerBalanceResponse(3500L, "UAH"));

        ResponseEntity<LedgerOperationResponse> refundResponse = restTemplate.postForEntity(
                "/ledger/refunds",
                new LedgerEntryRequest(paymentId, merchantId, 3500L, "UAH"),
                LedgerOperationResponse.class
        );
        assertThat(refundResponse.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(refundResponse.getBody()).isEqualTo(
                new LedgerOperationResponse(paymentId, merchantId, "REFUND", 3500L, "UAH", "RECORDED")
        );

        ResponseEntity<LedgerBalanceResponse> balanceAfterRefund = restTemplate.getForEntity(
                "/ledger/merchants/{merchantId}/balance?currency=UAH",
                LedgerBalanceResponse.class,
                merchantId
        );
        assertThat(balanceAfterRefund.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(balanceAfterRefund.getBody()).isEqualTo(new LedgerBalanceResponse(0L, "UAH"));

        ResponseEntity<String> invalidRequest = restTemplate.postForEntity(
                "/ledger/captures",
                new LedgerEntryRequest(null, "", -10L, "bad"),
                String.class
        );
        assertThat(invalidRequest.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        ResponseEntity<String> invalidBalanceQuery = restTemplate.getForEntity(
                "/ledger/merchants/{merchantId}/balance?currency=bad",
                String.class,
                merchantId
        );
        assertThat(invalidBalanceQuery.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }
}
