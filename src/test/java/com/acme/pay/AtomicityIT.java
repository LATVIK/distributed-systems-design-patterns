package com.acme.pay;

import com.acme.pay.provider.MockProviderClient;
import com.acme.pay.provider.ProviderAuthorizationResult;
import com.acme.pay.service.LedgerService;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class AtomicityIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoSpyBean
    private MockProviderClient mockProviderClient;

    @MockitoSpyBean
    private LedgerService ledgerService;

    @Test
    void ledgerFailureAfterProviderAuthorizationRollsBackEntireTransaction() {
        String merchantId = "m-atomicity-" + UUID.randomUUID();
        String cardToken = "tok_ok_atomicity_" + UUID.randomUUID();
        long amountMinor = 2500L;
        String currency = "UAH";

        AtomicReference<ProviderAuthorizationResult> capturedAuthResult = new AtomicReference<>();
        doAnswer(invocation -> {
            ProviderAuthorizationResult result = (ProviderAuthorizationResult) invocation.callRealMethod();
            capturedAuthResult.set(result);
            return result;
        }).when(mockProviderClient).authorize(eq(cardToken), eq(amountMinor), eq(currency));

        doThrow(new IllegalStateException("Simulated ledger failure after PSP authorization"))
                .when(ledgerService)
                .recordCapture(any());

        ResponseEntity<String> response = restTemplate.postForEntity(
                "/api/payments",
                new CreatePaymentPayload(merchantId, amountMinor, currency, cardToken),
                String.class
        );

        assertThat(response.getStatusCode().is5xxServerError())
                .as("Client must receive HTTP 5xx when LedgerService fails, not 201")
                .isTrue();

        assertThat(capturedAuthResult.get())
                .as("External provider authorization must have already succeeded before ledger crashed")
                .isNotNull();
        assertThat(capturedAuthResult.get().approved()).isTrue();
        assertThat(capturedAuthResult.get().providerRef()).isNotBlank();

        InOrder order = inOrder(mockProviderClient, ledgerService);
        order.verify(mockProviderClient).authorize(cardToken, amountMinor, currency);
        order.verify(ledgerService).recordCapture(any());

        assertThat(countRows("payments")).isZero();
        assertThat(countRows("fraud_decisions")).isZero();
        assertThat(countRows("ledger_entries")).isZero();
        assertThat(countRows("notification_log")).isZero();
        assertThat(countRows("daily_merchant_stats")).isZero();
    }

    private long countRows(String tableName) {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + tableName, Long.class);
        return count != null ? count : 0L;
    }

    private record CreatePaymentPayload(
            String merchantId,
            Long amountMinor,
            String currency,
            String cardToken
    ) {
    }
}
