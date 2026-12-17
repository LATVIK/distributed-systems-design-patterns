package com.acme.pay.payments;

import com.acme.pay.shared.PaymentId;

public interface PaymentApi {

    PaymentView createPayment(CreatePaymentCommand command);

    PaymentView getPayment(PaymentId paymentId);

    PaymentView refundPayment(PaymentId paymentId);
}
