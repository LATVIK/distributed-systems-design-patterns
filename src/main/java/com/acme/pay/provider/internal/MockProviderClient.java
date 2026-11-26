package com.acme.pay.provider.internal;

import com.acme.pay.provider.ProviderApi;
import com.acme.pay.provider.ProviderAuthorizationRequest;
import com.acme.pay.provider.ProviderAuthorizationResult;
import com.acme.pay.provider.ProviderRefundRequest;
import com.acme.pay.provider.ProviderRefundResult;
import com.acme.pay.provider.ProviderUnavailableException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
public class MockProviderClient implements ProviderApi {

    private final long latencyMs;

    public MockProviderClient(@Value("${provider.latency-ms:200}") long latencyMs) {
        this.latencyMs = latencyMs;
    }

    @Override
    public ProviderAuthorizationResult authorize(ProviderAuthorizationRequest request) {
        String cardToken = request.cardToken();
        if (cardToken == null || cardToken.isBlank()) {
            return ProviderAuthorizationResult.declined("INVALID_TOKEN");
        }

        if (cardToken.startsWith("tok_error")) {
            throw new ProviderUnavailableException("Mock PSP returned 5xx error for token: " + cardToken);
        }

        if (cardToken.startsWith("tok_decline")) {
            return ProviderAuthorizationResult.declined("PROVIDER_DECLINED");
        }

        if (cardToken.startsWith("tok_slow")) {
            simulateLatency();
            return ProviderAuthorizationResult.approved("psp_slow_" + UUID.randomUUID());
        }

        if (cardToken.startsWith("tok_ok")) {
            return ProviderAuthorizationResult.approved("psp_" + UUID.randomUUID());
        }

        return ProviderAuthorizationResult.declined("UNSUPPORTED_TOKEN");
    }

    @Override
    public ProviderRefundResult refund(ProviderRefundRequest request) {
        return ProviderRefundResult.completed("psp_refund_" + UUID.randomUUID());
    }

    private void simulateLatency() {
        if (latencyMs <= 0) {
            return;
        }
        try {
            Thread.sleep(latencyMs);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ProviderUnavailableException("Interrupted while waiting for mock PSP", ex);
        }
    }
}
