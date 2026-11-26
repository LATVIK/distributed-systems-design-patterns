package com.acme.pay.notifications;

import com.acme.pay.shared.MerchantId;
import com.acme.pay.shared.Money;
import com.acme.pay.shared.PaymentId;

/**
 * Transitional synchronous facade for Step B4.
 * Replaced by @ApplicationModuleListener on PaymentCompleted / PaymentRefunded in Step B5.
 */
public interface NotificationApi {

    void notifyPaymentCompleted(PaymentId paymentId, MerchantId merchantId, Money amount, String providerRef);

    void notifyPaymentRefunded(PaymentId paymentId, MerchantId merchantId, Money amount, String providerRef);
}
