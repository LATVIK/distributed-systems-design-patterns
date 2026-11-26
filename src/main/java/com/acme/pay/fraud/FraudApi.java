package com.acme.pay.fraud;

public interface FraudApi {

    FraudDecision check(FraudCheckRequest request);
}
