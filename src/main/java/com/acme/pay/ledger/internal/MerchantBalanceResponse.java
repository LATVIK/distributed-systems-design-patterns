package com.acme.pay.ledger.internal;

public record MerchantBalanceResponse(
        String merchantId,
        String currency,
        long balanceMinor
) {
}
