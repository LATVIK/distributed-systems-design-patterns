package com.acme.pay.payments.internal;

import com.acme.pay.fraud.FraudApi;
import com.acme.pay.fraud.FraudCheckRequest;
import com.acme.pay.fraud.FraudDecision;
import com.acme.pay.ledger.LedgerApi;
import com.acme.pay.payments.CreatePaymentCommand;
import com.acme.pay.payments.InvalidPaymentStateException;
import com.acme.pay.payments.PaymentApi;
import com.acme.pay.payments.PaymentCompleted;
import com.acme.pay.payments.PaymentNotFoundException;
import com.acme.pay.payments.PaymentRefunded;
import com.acme.pay.payments.PaymentView;
import com.acme.pay.provider.ProviderApi;
import com.acme.pay.provider.ProviderAuthorizationRequest;
import com.acme.pay.provider.ProviderAuthorizationResult;
import com.acme.pay.provider.ProviderRefundRequest;
import com.acme.pay.provider.ProviderRefundResult;
import com.acme.pay.provider.ProviderUnavailableException;
import com.acme.pay.shared.MerchantId;
import com.acme.pay.shared.Money;
import com.acme.pay.shared.PaymentId;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

@Service
public class PaymentService implements PaymentApi {

    private final PaymentRepository paymentRepository;
    private final FraudApi fraudApi;
    private final ProviderApi providerApi;
    private final LedgerApi ledgerApi;
    private final ApplicationEventPublisher events;
    private final boolean failAfterLedger;

    public PaymentService(
            PaymentRepository paymentRepository,
            FraudApi fraudApi,
            ProviderApi providerApi,
            LedgerApi ledgerApi,
            ApplicationEventPublisher events
    ) {
        this(paymentRepository, fraudApi, providerApi, ledgerApi, events, false);
    }

    @Autowired
    public PaymentService(
            PaymentRepository paymentRepository,
            FraudApi fraudApi,
            ProviderApi providerApi,
            LedgerApi ledgerApi,
            ApplicationEventPublisher events,
            @Value("${faults.fail-after-ledger:false}") boolean failAfterLedger
    ) {
        this.paymentRepository = paymentRepository;
        this.fraudApi = fraudApi;
        this.providerApi = providerApi;
        this.ledgerApi = ledgerApi;
        this.events = events;
        this.failAfterLedger = failAfterLedger;
    }

    @Override
    @Transactional
    public PaymentView createPayment(CreatePaymentCommand command) {
        UUID requestedId = command.paymentId();
        if (requestedId != null && paymentRepository.existsById(requestedId)) {
            throw new InvalidPaymentStateException("Payment already exists: " + requestedId);
        }
        UUID resolvedId = requestedId != null ? requestedId : UUID.randomUUID();
        Instant now = Instant.now();
        PaymentEntity payment = new PaymentEntity(
                resolvedId,
                command.merchantId().value(),
                command.amount().amountMinor(),
                command.amount().currency(),
                command.cardToken(),
                PaymentStatus.NEW,
                now,
                now
        );
        payment = paymentRepository.saveAndFlush(payment);

        PaymentId paymentId = PaymentId.of(payment.getId());
        MerchantId merchantId = command.merchantId();
        Money amount = command.amount();

        FraudDecision fraudDecision = fraudApi.check(
                new FraudCheckRequest(paymentId, merchantId, amount, command.cardToken())
        );
        if (fraudDecision.isRejected()) {
            payment.setStatus(PaymentStatus.FRAUD_REJECTED);
            payment.setUpdatedAt(Instant.now());
            return toView(paymentRepository.save(payment));
        }

        ProviderAuthorizationResult authorization = providerApi.authorize(
                new ProviderAuthorizationRequest(command.cardToken(), amount)
        );
        if (!authorization.approved()) {
            payment.setStatus(PaymentStatus.DECLINED);
            payment.setUpdatedAt(Instant.now());
            return toView(paymentRepository.save(payment));
        }

        payment.setProviderRef(authorization.providerRef());
        ledgerApi.recordCapture(paymentId, merchantId, amount);
        if (failAfterLedger) {
            throw new IllegalStateException("Simulated failure after ledger capture (faults.fail-after-ledger=true)");
        }

        Instant completedAt = Instant.now();
        payment.setStatus(PaymentStatus.COMPLETED);
        payment.setUpdatedAt(completedAt);
        payment = paymentRepository.save(payment);

        events.publishEvent(new PaymentCompleted(
                paymentId,
                merchantId,
                amount,
                payment.getProviderRef(),
                completedAt
        ));

        return toView(payment);
    }

    @Override
    @Transactional(readOnly = true)
    public PaymentView getPayment(PaymentId paymentId) {
        PaymentEntity payment = paymentRepository.findById(paymentId.value())
                .orElseThrow(() -> new PaymentNotFoundException(paymentId.value()));
        return toView(payment);
    }

    @Override
    @Transactional
    public PaymentView refundPayment(PaymentId paymentId) {
        PaymentEntity payment = paymentRepository.findByIdForUpdate(paymentId.value())
                .orElseThrow(() -> new PaymentNotFoundException(paymentId.value()));

        if (payment.getStatus() != PaymentStatus.COMPLETED) {
            throw new InvalidPaymentStateException(
                    "Refund is allowed only for COMPLETED payments, current status: " + payment.getStatus()
            );
        }

        MerchantId merchantId = MerchantId.of(payment.getMerchantId());
        Money amount = Money.of(payment.getAmountMinor(), payment.getCurrency());

        ProviderRefundResult refundResult = providerApi.refund(
                new ProviderRefundRequest(payment.getProviderRef(), amount)
        );
        if (!refundResult.refunded()) {
            throw new ProviderUnavailableException("Provider rejected refund for payment: " + paymentId.value());
        }

        ledgerApi.recordRefund(paymentId, merchantId, amount);

        Instant refundedAt = Instant.now();
        payment.setStatus(PaymentStatus.REFUNDED);
        payment.setUpdatedAt(refundedAt);
        payment = paymentRepository.save(payment);

        events.publishEvent(new PaymentRefunded(
                paymentId,
                merchantId,
                amount,
                payment.getProviderRef(),
                refundedAt
        ));

        return toView(payment);
    }

    private static PaymentView toView(PaymentEntity entity) {
        return new PaymentView(
                entity.getId(),
                entity.getMerchantId(),
                entity.getAmountMinor(),
                entity.getCurrency(),
                entity.getCardToken(),
                entity.getStatus().name(),
                entity.getProviderRef(),
                entity.getCreatedAt(),
                entity.getUpdatedAt()
        );
    }
}
