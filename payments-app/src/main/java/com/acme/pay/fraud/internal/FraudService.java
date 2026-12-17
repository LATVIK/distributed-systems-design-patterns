package com.acme.pay.fraud.internal;

import com.acme.pay.fraud.FraudApi;
import com.acme.pay.fraud.FraudCheckRequest;
import com.acme.pay.fraud.FraudDecision;
import com.acme.pay.fraud.FraudDecisionStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

@Service
public class FraudService implements FraudApi {

    public static final long AMOUNT_LIMIT_MINOR = 1_000_000L;
    public static final long MAX_PAYMENTS_PER_MINUTE = 5L;

    private final FraudDecisionRepository fraudDecisionRepository;

    public FraudService(FraudDecisionRepository fraudDecisionRepository) {
        this.fraudDecisionRepository = fraudDecisionRepository;
    }

    @Override
    @Transactional
    public FraudDecision check(FraudCheckRequest request) {
        Instant now = Instant.now();

        if (request.amount().amountMinor() > AMOUNT_LIMIT_MINOR) {
            return saveDecision(request, FraudDecisionStatus.REJECT, "AMOUNT_LIMIT", now);
        }

        Instant windowStart = now.minusSeconds(60);
        long priorChecksInLastMinute = fraudDecisionRepository.countByCardTokenAndCreatedAtAfter(
                request.cardToken(),
                windowStart
        );
        if (priorChecksInLastMinute >= MAX_PAYMENTS_PER_MINUTE) {
            return saveDecision(request, FraudDecisionStatus.REJECT, "VELOCITY", now);
        }

        return saveDecision(request, FraudDecisionStatus.ACCEPT, null, now);
    }

    private FraudDecision saveDecision(
            FraudCheckRequest request,
            FraudDecisionStatus status,
            String reason,
            Instant createdAt
    ) {
        FraudDecisionEntity entity = new FraudDecisionEntity(
                UUID.randomUUID(),
                request.paymentId().value(),
                request.cardToken(),
                status,
                reason,
                createdAt
        );
        fraudDecisionRepository.save(entity);
        return new FraudDecision(status, reason);
    }
}
