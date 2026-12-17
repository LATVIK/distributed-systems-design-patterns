package com.acme.pay.fraud.internal;

import com.acme.pay.fraud.FraudDecisionStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "fraud_decisions", schema = "fraud")
public class FraudDecisionEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "payment_id", nullable = false, updatable = false)
    private UUID paymentId;

    @Column(name = "card_token", nullable = false, length = 128)
    private String cardToken;

    @Enumerated(EnumType.STRING)
    @Column(name = "decision", nullable = false, length = 16)
    private FraudDecisionStatus decision;

    @Column(name = "reason", length = 64)
    private String reason;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected FraudDecisionEntity() {
    }

    public FraudDecisionEntity(
            UUID id,
            UUID paymentId,
            String cardToken,
            FraudDecisionStatus decision,
            String reason,
            Instant createdAt
    ) {
        this.id = id;
        this.paymentId = paymentId;
        this.cardToken = cardToken;
        this.decision = decision;
        this.reason = reason;
        this.createdAt = createdAt;
    }

    @PrePersist
    void onCreate() {
        if (this.id == null) {
            this.id = UUID.randomUUID();
        }
        if (this.createdAt == null) {
            this.createdAt = Instant.now();
        }
    }

    public UUID getId() {
        return id;
    }

    public UUID getPaymentId() {
        return paymentId;
    }

    public String getCardToken() {
        return cardToken;
    }

    public FraudDecisionStatus getDecision() {
        return decision;
    }

    public String getReason() {
        return reason;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
