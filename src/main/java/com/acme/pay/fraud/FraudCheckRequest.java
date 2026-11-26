package com.acme.pay.fraud;

import com.acme.pay.shared.MerchantId;
import com.acme.pay.shared.Money;
import com.acme.pay.shared.PaymentId;

public record FraudCheckRequest(
        PaymentId paymentId,
        MerchantId merchantId,
        Money amount,
        String cardToken
) {
}
