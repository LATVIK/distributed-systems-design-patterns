package com.acme.pay.fraud.internal;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface FraudDecisionRepository extends JpaRepository<FraudDecisionEntity, UUID> {

    List<FraudDecisionEntity> findByPaymentId(UUID paymentId);

    long countByCardTokenAndCreatedAtAfter(String cardToken, Instant since);
}
