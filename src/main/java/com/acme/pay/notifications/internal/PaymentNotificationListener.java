package com.acme.pay.notifications.internal;

import com.acme.pay.payments.PaymentCompleted;
import com.acme.pay.payments.PaymentRefunded;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

@Component
public class PaymentNotificationListener {

    private final NotificationService notificationService;

    public PaymentNotificationListener(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @ApplicationModuleListener
    public void on(PaymentCompleted event) {
        notificationService.notifyPaymentCompleted(
                event.paymentId(),
                event.merchantId(),
                event.amount(),
                event.providerRef()
        );
    }

    @ApplicationModuleListener
    public void on(PaymentRefunded event) {
        notificationService.notifyPaymentRefunded(
                event.paymentId(),
                event.merchantId(),
                event.amount(),
                event.providerRef()
        );
    }
}
