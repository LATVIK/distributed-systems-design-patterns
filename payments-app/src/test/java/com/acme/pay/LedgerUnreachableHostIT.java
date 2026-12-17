package com.acme.pay;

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

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "ledger.mode=remote",
                "ledger.base-url=http://nonexistent-ledger-host.invalid:8082"
        }
)
@Testcontainers
class LedgerUnreachableHostIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void unreachableLedgerDnsReturns502Not400AndRollsBackPaymentsDb() {
        String merchantId = "m-dns-" + UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();

        ResponseEntity<String> response = restTemplate.postForEntity(
                "/api/payments",
                new CreatePaymentPayload(paymentId, merchantId, 2000L, "UAH", "tok_ok"),
                String.class
        );

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);

        Long paymentsCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM payments.payments WHERE id = ?",
                Long.class,
                paymentId
        );
        assertThat(paymentsCount).isZero();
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
