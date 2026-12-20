package com.acme.pay.payments.internal;

import com.acme.pay.payments.PaymentCompleted;
import com.acme.pay.payments.PaymentRefunded;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "events.mode", havingValue = "naive")
class NaivePublisher {

    private final PaymentKafkaEventSupport support;
    private final PaymentEventFaults faults;

    NaivePublisher(PaymentKafkaEventSupport support, PaymentEventFaults faults) {
        this.support = support;
        this.faults = faults;
    }

    @EventListener
    void on(PaymentCompleted event) {
        publish(support.toRecord(event));
    }

    @EventListener
    void on(PaymentRefunded event) {
        publish(support.toRecord(event));
    }

    private void publish(ProducerRecord<String, String> record) {
        support.sendAndWait(record);
        faults.failAfterPublishIfEnabled();
    }
}
