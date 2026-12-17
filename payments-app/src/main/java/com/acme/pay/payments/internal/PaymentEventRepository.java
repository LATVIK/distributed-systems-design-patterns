package com.acme.pay.payments.internal;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;

public interface PaymentEventRepository extends JpaRepository<PaymentEventRecord, Long> {

    List<PaymentEventRecord> findByIdGreaterThanAndOccurredAtBeforeOrderByIdAsc(
            long after,
            Instant cutoff,
            Pageable pageable
    );
}
