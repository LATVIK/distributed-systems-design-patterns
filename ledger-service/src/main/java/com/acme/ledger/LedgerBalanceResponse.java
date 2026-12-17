package com.acme.ledger;

public record LedgerBalanceResponse(
        long amountMinor,
        String currency
) {
}
