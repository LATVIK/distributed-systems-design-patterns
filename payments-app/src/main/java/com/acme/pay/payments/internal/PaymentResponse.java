package com.acme.pay.payments.internal;

import com.acme.pay.payments.PaymentView;

import java.time.Instant;
import java.util.UUID;

public record PaymentResponse(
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

    public static PaymentResponse from(PaymentView view) {
        return new PaymentResponse(
                view.id(),
                view.merchantId(),
                view.amountMinor(),
                view.currency(),
                view.cardToken(),
                view.status(),
                view.providerRef(),
                view.createdAt(),
                view.updatedAt()
        );
    }
}
