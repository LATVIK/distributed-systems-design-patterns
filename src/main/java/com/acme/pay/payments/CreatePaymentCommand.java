package com.acme.pay.payments;

import com.acme.pay.shared.MerchantId;
import com.acme.pay.shared.Money;

public record CreatePaymentCommand(
        MerchantId merchantId,
        Money amount,
        String cardToken
) {
}
