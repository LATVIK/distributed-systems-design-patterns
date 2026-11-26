package com.acme.pay.controller;

public record MerchantBalanceResponse(
        String merchantId,
        String currency,
        long balanceMinor
) {
}
