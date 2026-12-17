package com.acme.pay.payments;

import com.acme.pay.shared.MerchantId;
import com.acme.pay.shared.Money;

import java.util.Objects;
import java.util.UUID;

public record CreatePaymentCommand(
        UUID paymentId,
        MerchantId merchantId,
        Money amount,
        String cardToken
) {
    public CreatePaymentCommand(MerchantId merchantId, Money amount, String cardToken) {
        this(null, merchantId, amount, cardToken);
    }

    public CreatePaymentCommand {
        Objects.requireNonNull(merchantId, "merchantId must not be null");
        if (amount == null || amount.amountMinor() <= 0) {
            throw new IllegalArgumentException("amountMinor must be positive");
        }
        if (cardToken == null || cardToken.isBlank()) {
            throw new IllegalArgumentException("cardToken must not be blank");
        }
    }
}
