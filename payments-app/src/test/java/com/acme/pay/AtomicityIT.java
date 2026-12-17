package com.acme.pay;

import com.acme.pay.ledger.LedgerApi;
import com.acme.pay.provider.ProviderApi;
import com.acme.pay.provider.ProviderAuthorizationRequest;
import com.acme.pay.provider.ProviderAuthorizationResult;
import com.acme.pay.shared.Money;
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

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "ledger.mode=local"
)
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
    private ProviderApi providerApi;

    @MockitoSpyBean
    private LedgerApi ledgerApi;

    @Test
    void ledgerFailureAfterProviderAuthorizationRollsBackEntireTransaction() {
        String merchantId = "m-atomicity-" + UUID.randomUUID();
        String cardToken = "tok_ok_atomicity_" + UUID.randomUUID();
        long amountMinor = 2500L;
        String currency = "UAH";

        ProviderAuthorizationRequest expectedAuthRequest =
                new ProviderAuthorizationRequest(cardToken, Money.of(amountMinor, currency));

        AtomicReference<ProviderAuthorizationResult> capturedAuthResult = new AtomicReference<>();
        doAnswer(invocation -> {
            ProviderAuthorizationResult result = (ProviderAuthorizationResult) invocation.callRealMethod();
            capturedAuthResult.set(result);
            return result;
        }).when(providerApi).authorize(eq(expectedAuthRequest));

        doThrow(new IllegalStateException("Simulated ledger failure after PSP authorization"))
                .when(ledgerApi)
                .recordCapture(any(), any(), any());

        long paymentsBefore = countRows("payments.payments");
        long eventsBefore = countRows("payments.payment_events");
        long fraudBefore = countRows("fraud.fraud_decisions");
        long ledgerBefore = countRows("ledger.ledger_entries");
        long notificationsBefore = countRows("notifications.notification_log");

        ResponseEntity<String> response = restTemplate.postForEntity(
                "/api/payments",
                new CreatePaymentPayload(merchantId, amountMinor, currency, cardToken),
                String.class
        );

        assertThat(response.getStatusCode().is5xxServerError())
                .as("Client must receive HTTP 5xx when LedgerApi fails, not 201")
                .isTrue();

        assertThat(capturedAuthResult.get())
                .as("External provider authorization must have already succeeded before ledger crashed")
                .isNotNull();
        assertThat(capturedAuthResult.get().approved()).isTrue();
        assertThat(capturedAuthResult.get().providerRef()).isNotBlank();

        InOrder order = inOrder(providerApi, ledgerApi);
        order.verify(providerApi).authorize(expectedAuthRequest);
        order.verify(ledgerApi).recordCapture(any(), any(), any());

        assertThat(countRows("payments.payments")).isEqualTo(paymentsBefore);
        assertThat(countRows("payments.payment_events")).isEqualTo(eventsBefore);
        assertThat(countRows("fraud.fraud_decisions")).isEqualTo(fraudBefore);
        assertThat(countRows("ledger.ledger_entries")).isEqualTo(ledgerBefore);
        assertThat(countRows("notifications.notification_log")).isEqualTo(notificationsBefore);
    }

    private long countRows(String qualifiedTableName) {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + qualifiedTableName, Long.class);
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
