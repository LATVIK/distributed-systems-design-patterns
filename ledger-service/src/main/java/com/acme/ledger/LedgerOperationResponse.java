package com.acme.ledger;

import java.util.UUID;

public record LedgerOperationResponse(
        UUID paymentId,
        String merchantId,
        String operation,
        long amountMinor,
        String currency,
        String status
) {
}
