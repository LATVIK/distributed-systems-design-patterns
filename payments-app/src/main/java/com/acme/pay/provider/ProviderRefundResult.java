package com.acme.pay.provider;

public record ProviderRefundResult(
        boolean refunded,
        String refundRef
) {

    public static ProviderRefundResult completed(String refundRef) {
        return new ProviderRefundResult(true, refundRef);
    }
}
