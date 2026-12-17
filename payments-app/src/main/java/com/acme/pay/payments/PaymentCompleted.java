package com.acme.pay.payments;

import com.acme.pay.shared.MerchantId;
import com.acme.pay.shared.Money;
import com.acme.pay.shared.PaymentId;

import java.time.Instant;
import java.util.Objects;

public record PaymentCompleted(
        PaymentId paymentId,
        MerchantId merchantId,
        Money amount,
        String providerRef,
        Instant completedAt
) {
    public PaymentCompleted {
        Objects.requireNonNull(paymentId, "paymentId must not be null");
        Objects.requireNonNull(merchantId, "merchantId must not be null");
        Objects.requireNonNull(amount, "amount must not be null");
        Objects.requireNonNull(completedAt, "completedAt must not be null");
    }
}
