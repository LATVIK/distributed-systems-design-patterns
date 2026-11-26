package com.acme.pay.service;

import com.acme.pay.entity.FraudDecisionEntity;
import com.acme.pay.entity.FraudDecisionType;
import com.acme.pay.entity.PaymentEntity;
import com.acme.pay.repository.FraudDecisionRepository;
import com.acme.pay.repository.PaymentRepository;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.UUID;

@Service
public class FraudService {

    public static final long AMOUNT_LIMIT_MINOR = 1_000_000L;
    public static final long MAX_PAYMENTS_PER_MINUTE = 5L;

    private final FraudDecisionRepository fraudDecisionRepository;
    private final PaymentRepository paymentRepository;

    public FraudService(
            FraudDecisionRepository fraudDecisionRepository,
            PaymentRepository paymentRepository
    ) {
        this.fraudDecisionRepository = fraudDecisionRepository;
        this.paymentRepository = paymentRepository;
    }

    public FraudDecisionEntity check(PaymentEntity payment) {
        Instant now = Instant.now();

        if (payment.getAmountMinor() > AMOUNT_LIMIT_MINOR) {
            return saveDecision(payment, FraudDecisionType.REJECT, "AMOUNT_LIMIT", now);
        }

        Instant windowStart = now.minusSeconds(60);
        long priorPaymentsInLastMinute = paymentRepository.countByCardTokenAndCreatedAtAfterAndIdNot(
                payment.getCardToken(),
                windowStart,
                payment.getId()
        );
        if (priorPaymentsInLastMinute >= MAX_PAYMENTS_PER_MINUTE) {
            return saveDecision(payment, FraudDecisionType.REJECT, "VELOCITY", now);
        }

        return saveDecision(payment, FraudDecisionType.ACCEPT, null, now);
    }

    private FraudDecisionEntity saveDecision(
            PaymentEntity payment,
            FraudDecisionType decision,
            String reason,
            Instant createdAt
    ) {
        FraudDecisionEntity entity = new FraudDecisionEntity(
                UUID.randomUUID(),
                payment,
                decision,
                reason,
                createdAt
        );
        return fraudDecisionRepository.save(entity);
    }
}
