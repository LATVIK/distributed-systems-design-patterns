package com.acme.pay.payments.internal;

import com.acme.pay.fraud.FraudApi;
import com.acme.pay.fraud.FraudCheckRequest;
import com.acme.pay.fraud.FraudDecision;
import com.acme.pay.ledger.LedgerApi;
import com.acme.pay.notifications.NotificationApi;
import com.acme.pay.payments.CreatePaymentCommand;
import com.acme.pay.payments.InvalidPaymentStateException;
import com.acme.pay.payments.PaymentApi;
import com.acme.pay.payments.PaymentNotFoundException;
import com.acme.pay.payments.PaymentView;
import com.acme.pay.provider.ProviderApi;
import com.acme.pay.provider.ProviderAuthorizationRequest;
import com.acme.pay.provider.ProviderAuthorizationResult;
import com.acme.pay.provider.ProviderRefundRequest;
import com.acme.pay.provider.ProviderRefundResult;
import com.acme.pay.provider.ProviderUnavailableException;
import com.acme.pay.reporting.ReportingApi;
import com.acme.pay.shared.MerchantId;
import com.acme.pay.shared.Money;
import com.acme.pay.shared.PaymentId;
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
    private final NotificationApi notificationApi;
    private final ReportingApi reportingApi;

    public PaymentService(
            PaymentRepository paymentRepository,
            FraudApi fraudApi,
            ProviderApi providerApi,
            LedgerApi ledgerApi,
            NotificationApi notificationApi,
            ReportingApi reportingApi
    ) {
        this.paymentRepository = paymentRepository;
        this.fraudApi = fraudApi;
        this.providerApi = providerApi;
        this.ledgerApi = ledgerApi;
        this.notificationApi = notificationApi;
        this.reportingApi = reportingApi;
    }

    @Override
    @Transactional
    public PaymentView createPayment(CreatePaymentCommand command) {
        Instant now = Instant.now();
        PaymentEntity payment = new PaymentEntity(
                UUID.randomUUID(),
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

        Instant completedAt = Instant.now();
        payment.setStatus(PaymentStatus.COMPLETED);
        payment.setUpdatedAt(completedAt);
        payment = paymentRepository.save(payment);

        notificationApi.notifyPaymentCompleted(paymentId, merchantId, amount, payment.getProviderRef());
        reportingApi.recordPaymentCompleted(merchantId, amount, completedAt);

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
        PaymentEntity payment = paymentRepository.findById(paymentId.value())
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

        notificationApi.notifyPaymentRefunded(paymentId, merchantId, amount, payment.getProviderRef());
        reportingApi.recordPaymentRefunded(merchantId, amount, refundedAt);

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
