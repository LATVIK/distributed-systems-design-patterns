package com.acme.pay.service;

import com.acme.pay.entity.FraudDecisionEntity;
import com.acme.pay.entity.FraudDecisionType;
import com.acme.pay.entity.LedgerDirection;
import com.acme.pay.entity.LedgerEntryEntity;
import com.acme.pay.entity.PaymentEntity;
import com.acme.pay.entity.PaymentStatus;
import com.acme.pay.provider.MockProviderClient;
import com.acme.pay.provider.ProviderAuthorizationResult;
import com.acme.pay.repository.LedgerEntryRepository;
import com.acme.pay.repository.PaymentRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class PaymentService {

    private final PaymentRepository paymentRepository;
    private final LedgerEntryRepository ledgerEntryRepository;
    private final FraudService fraudService;
    private final MockProviderClient mockProviderClient;
    private final LedgerService ledgerService;
    private final NotificationService notificationService;
    private final ReportService reportService;

    public PaymentService(
            PaymentRepository paymentRepository,
            LedgerEntryRepository ledgerEntryRepository,
            FraudService fraudService,
            MockProviderClient mockProviderClient,
            LedgerService ledgerService,
            NotificationService notificationService,
            ReportService reportService
    ) {
        this.paymentRepository = paymentRepository;
        this.ledgerEntryRepository = ledgerEntryRepository;
        this.fraudService = fraudService;
        this.mockProviderClient = mockProviderClient;
        this.ledgerService = ledgerService;
        this.notificationService = notificationService;
        this.reportService = reportService;
    }

    @Transactional
    public PaymentEntity createPayment(String merchantId, long amountMinor, String currency, String cardToken) {
        Instant now = Instant.now();
        PaymentEntity payment = new PaymentEntity(
                UUID.randomUUID(),
                merchantId,
                amountMinor,
                currency,
                cardToken,
                PaymentStatus.NEW,
                now,
                now
        );
        payment = paymentRepository.saveAndFlush(payment);

        FraudDecisionEntity fraudDecision = fraudService.check(payment);
        if (fraudDecision.getDecision() == FraudDecisionType.REJECT) {
            payment.setStatus(PaymentStatus.FRAUD_REJECTED);
            payment.setUpdatedAt(Instant.now());
            return paymentRepository.save(payment);
        }

        ProviderAuthorizationResult authorization = mockProviderClient.authorize(
                payment.getCardToken(),
                payment.getAmountMinor(),
                payment.getCurrency()
        );
        if (!authorization.approved()) {
            payment.setStatus(PaymentStatus.DECLINED);
            payment.setUpdatedAt(Instant.now());
            return paymentRepository.save(payment);
        }

        payment.setProviderRef(authorization.providerRef());
        ledgerService.recordCapture(payment);
        verifyDoubleEntryInvariant(payment.getId());

        payment.setStatus(PaymentStatus.COMPLETED);
        payment.setUpdatedAt(Instant.now());
        payment = paymentRepository.save(payment);

        notificationService.notifyMerchant(payment);
        reportService.onPaymentCompleted(payment);

        return payment;
    }

    @Transactional(readOnly = true)
    public PaymentEntity getPayment(UUID paymentId) {
        return paymentRepository.findById(paymentId)
                .orElseThrow(() -> new PaymentNotFoundException(paymentId));
    }

    @Transactional
    public PaymentEntity refundPayment(UUID paymentId) {
        PaymentEntity payment = paymentRepository.findById(paymentId)
                .orElseThrow(() -> new PaymentNotFoundException(paymentId));

        if (payment.getStatus() != PaymentStatus.COMPLETED) {
            throw new InvalidPaymentStateException(
                    "Refund is allowed only for COMPLETED payments, current status: " + payment.getStatus()
            );
        }

        ledgerService.recordRefund(payment);
        verifyDoubleEntryInvariant(payment.getId());

        payment.setStatus(PaymentStatus.REFUNDED);
        payment.setUpdatedAt(Instant.now());
        payment = paymentRepository.save(payment);

        notificationService.notifyMerchant(payment, "PAYMENT_REFUNDED");
        reportService.onPaymentRefunded(payment);

        return payment;
    }

    private void verifyDoubleEntryInvariant(UUID paymentId) {
        List<LedgerEntryEntity> entries = ledgerEntryRepository.findByPaymentId(paymentId);
        long debitSum = entries.stream()
                .filter(entry -> entry.getDirection() == LedgerDirection.DEBIT)
                .mapToLong(LedgerEntryEntity::getAmountMinor)
                .sum();
        long creditSum = entries.stream()
                .filter(entry -> entry.getDirection() == LedgerDirection.CREDIT)
                .mapToLong(LedgerEntryEntity::getAmountMinor)
                .sum();
        if (entries.isEmpty() || debitSum != creditSum) {
            throw new IllegalStateException(
                    "Ledger double-entry invariant violated for payment " + paymentId
                            + ": debit=" + debitSum + ", credit=" + creditSum
            );
        }
    }
}
