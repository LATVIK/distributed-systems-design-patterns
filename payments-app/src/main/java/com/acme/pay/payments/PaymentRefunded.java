package com.acme.pay.payments;

import com.acme.pay.shared.MerchantId;
import com.acme.pay.shared.Money;
import com.acme.pay.shared.PaymentId;

import java.time.Instant;
import java.util.Objects;

public record PaymentRefunded(
        PaymentId paymentId,
        MerchantId merchantId,
        Money amount,
        String providerRef,
        Instant refundedAt
) {
    public PaymentRefunded {
        Objects.requireNonNull(paymentId, "paymentId must not be null");
        Objects.requireNonNull(merchantId, "merchantId must not be null");
        Objects.requireNonNull(amount, "amount must not be null");
        Objects.requireNonNull(refundedAt, "refundedAt must not be null");
    }
}
