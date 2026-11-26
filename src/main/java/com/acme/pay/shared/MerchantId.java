package com.acme.pay.shared;

public record MerchantId(String value) {

    public MerchantId {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("merchantId must not be blank");
        }
    }

    public static MerchantId of(String value) {
        return new MerchantId(value);
    }
}
