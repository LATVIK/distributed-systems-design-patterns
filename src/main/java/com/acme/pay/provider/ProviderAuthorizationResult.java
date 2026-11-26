package com.acme.pay.provider;

public record ProviderAuthorizationResult(
        boolean approved,
        String providerRef,
        String declineReason
) {

    public static ProviderAuthorizationResult approved(String providerRef) {
        return new ProviderAuthorizationResult(true, providerRef, null);
    }

    public static ProviderAuthorizationResult declined(String declineReason) {
        return new ProviderAuthorizationResult(false, null, declineReason);
    }
}
