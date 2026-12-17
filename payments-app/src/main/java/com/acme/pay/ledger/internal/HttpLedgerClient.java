package com.acme.pay.ledger.internal;

import com.acme.pay.ledger.LedgerApi;
import com.acme.pay.shared.MerchantId;
import com.acme.pay.shared.Money;
import com.acme.pay.shared.PaymentId;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

import java.util.UUID;

/**
 * Anti-Corruption Layer (ACL) adapting the domain {@link LedgerApi} to the external ledger-service HTTP contract.
 */
class HttpLedgerClient implements LedgerApi {

    private final RestClient restClient;

    HttpLedgerClient(RestClient restClient) {
        this.restClient = restClient;
    }

    @Override
    public void recordCapture(PaymentId paymentId, MerchantId merchantId, Money amount) {
        restClient.post()
                .uri("/ledger/captures")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new LedgerMutationRequest(
                        paymentId.value(),
                        merchantId.value(),
                        amount.amountMinor(),
                        amount.currency()
                ))
                .retrieve()
                .toBodilessEntity();
    }

    @Override
    public void recordRefund(PaymentId paymentId, MerchantId merchantId, Money amount) {
        restClient.post()
                .uri("/ledger/refunds")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new LedgerMutationRequest(
                        paymentId.value(),
                        merchantId.value(),
                        amount.amountMinor(),
                        amount.currency()
                ))
                .retrieve()
                .toBodilessEntity();
    }

    @Override
    public Money balance(MerchantId merchantId, String currency) {
        LedgerBalanceResponse response = restClient.get()
                .uri("/ledger/merchants/{merchantId}/balance?currency={currency}", merchantId.value(), currency)
                .retrieve()
                .body(LedgerBalanceResponse.class);
        if (response == null) {
            throw new IllegalStateException("Empty balance response from ledger-service for merchant " + merchantId.value());
        }
        return Money.of(response.amountMinor(), response.currency());
    }

    private record LedgerMutationRequest(
            UUID paymentId,
            String merchantId,
            long amountMinor,
            String currency
    ) {
    }

    private record LedgerBalanceResponse(
            long amountMinor,
            String currency
    ) {
    }
}
