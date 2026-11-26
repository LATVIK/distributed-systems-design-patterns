package com.acme.pay.controller;

import com.acme.pay.entity.PaymentEntity;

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

    public static PaymentResponse from(PaymentEntity entity) {
        return new PaymentResponse(
                entity.getId(),
                entity.getMerchantId(),
                entity.getAmountMinor(),
                entity.getCurrency(),
                entity.getCardToken(),
                entity.getStatus().name(),
                entity.getProviderRef(),
                entity.getCreatedAt(),
                entity.getUpdatedAt()
        );
    }
}
