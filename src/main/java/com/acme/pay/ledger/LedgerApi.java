package com.acme.pay.ledger;

import com.acme.pay.shared.MerchantId;
import com.acme.pay.shared.Money;
import com.acme.pay.shared.PaymentId;

public interface LedgerApi {

    void recordCapture(PaymentId paymentId, MerchantId merchantId, Money amount);

    void recordRefund(PaymentId paymentId, MerchantId merchantId, Money amount);

    Money balance(MerchantId merchantId, String currency);
}
