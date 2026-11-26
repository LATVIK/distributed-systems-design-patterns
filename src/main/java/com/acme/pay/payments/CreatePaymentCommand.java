package com.acme.pay.payments;

import com.acme.pay.shared.MerchantId;
import com.acme.pay.shared.Money;

import java.util.Objects;

public record CreatePaymentCommand(
        MerchantId merchantId,
        Money amount,
        String cardToken
) {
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
