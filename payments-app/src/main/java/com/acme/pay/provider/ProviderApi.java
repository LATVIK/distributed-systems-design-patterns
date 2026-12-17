package com.acme.pay.provider;

public interface ProviderApi {

    ProviderAuthorizationResult authorize(ProviderAuthorizationRequest request);

    ProviderRefundResult refund(ProviderRefundRequest request);
}
