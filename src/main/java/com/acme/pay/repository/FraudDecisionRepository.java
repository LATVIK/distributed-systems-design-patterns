package com.acme.pay.repository;

import com.acme.pay.entity.FraudDecisionEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface FraudDecisionRepository extends JpaRepository<FraudDecisionEntity, UUID> {

    List<FraudDecisionEntity> findByPaymentId(UUID paymentId);
}
