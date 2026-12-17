package com.acme.pay.provider;

import com.acme.pay.shared.Money;

public record ProviderAuthorizationRequest(
        String cardToken,
        Money amount
) {
}
