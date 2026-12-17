package com.acme.pay.payments.internal;

import java.time.Instant;
import java.util.UUID;

public record PaymentEventDto(
        long id,
        UUID eventId,
        String eventType,
        UUID paymentId,
        String merchantId,
        long amountMinor,
        String currency,
        Instant occurredAt,
        int schemaVersion
) {

    public static PaymentEventDto from(PaymentEventRecord record) {
        return new PaymentEventDto(
                record.getId(),
                record.getEventId(),
                record.getEventType(),
                record.getPaymentId(),
                record.getMerchantId(),
                record.getAmountMinor(),
                record.getCurrency(),
                record.getOccurredAt(),
                record.getSchemaVersion()
        );
    }
}
