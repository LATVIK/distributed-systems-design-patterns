package com.acme.pay.fraud;

public record FraudDecision(
        FraudDecisionStatus status,
        String reason
) {

    public boolean isRejected() {
        return status == FraudDecisionStatus.REJECT;
    }

    public boolean isAccepted() {
        return status == FraudDecisionStatus.ACCEPT;
    }
}
