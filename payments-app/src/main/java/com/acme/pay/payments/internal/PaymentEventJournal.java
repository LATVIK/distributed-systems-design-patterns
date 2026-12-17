package com.acme.pay.payments.internal;

import com.acme.pay.payments.PaymentCompleted;
import com.acme.pay.payments.PaymentRefunded;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
class PaymentEventJournal {

    private final PaymentEventRepository events;

    PaymentEventJournal(PaymentEventRepository events) {
        this.events = events;
    }

    @EventListener
    void on(PaymentCompleted event) {
        events.save(PaymentEventRecord.completed(event));
    }

    @EventListener
    void on(PaymentRefunded event) {
        events.save(PaymentEventRecord.refunded(event));
    }
}
