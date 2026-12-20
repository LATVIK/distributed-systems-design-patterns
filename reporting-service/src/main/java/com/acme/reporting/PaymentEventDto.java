package com.acme.reporting;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.time.Instant;
import java.util.UUID;

@JsonIgnoreProperties(ignoreUnknown = true)
public record PaymentEventDto(
        UUID eventId,
        String eventType,
        UUID paymentId,
        String merchantId,
        long amountMinor,
        String currency,
        Instant occurredAt,
        int schemaVersion
) {
}
