package com.acme.pay.provider;

import com.acme.pay.shared.Money;

public record ProviderRefundRequest(
        String providerRef,
        Money amount
) {
}
