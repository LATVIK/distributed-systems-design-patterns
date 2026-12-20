package com.acme.pay.payments.internal;

import com.acme.pay.payments.PaymentCompleted;
import com.acme.pay.payments.PaymentRefunded;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
@ConditionalOnProperty(name = "events.mode", havingValue = "after-commit")
class AfterCommitPublisher {

    private final PaymentKafkaEventSupport support;
    private final PaymentEventFaults faults;

    AfterCommitPublisher(PaymentKafkaEventSupport support, PaymentEventFaults faults) {
        this.support = support;
        this.faults = faults;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void on(PaymentCompleted event) {
        publish(support.toRecord(event));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void on(PaymentRefunded event) {
        publish(support.toRecord(event));
    }

    private void publish(ProducerRecord<String, String> record) {
        faults.crashBeforePublishIfEnabled();
        support.sendAndWait(record);
    }
}
