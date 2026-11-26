package com.acme.pay.repository;

import com.acme.pay.entity.PaymentEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.UUID;

public interface PaymentRepository extends JpaRepository<PaymentEntity, UUID> {

    long countByCardTokenAndCreatedAtAfter(String cardToken, Instant since);

    long countByCardTokenAndCreatedAtAfterAndIdNot(String cardToken, Instant since, UUID id);
}
