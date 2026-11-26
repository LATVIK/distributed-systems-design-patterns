package com.acme.pay.payments;

import java.time.Instant;
import java.util.UUID;

public record PaymentView(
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
}
