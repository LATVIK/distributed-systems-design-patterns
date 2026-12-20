package com.acme.pay.payments.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class PaymentEventFaults {

    private static final Logger log = LoggerFactory.getLogger(PaymentEventFaults.class);

    private final boolean failAfterPublish;
    private final boolean crashBeforePublish;
    private final boolean failAfterOutbox;
    private final boolean relayCrashAfterSend;

    PaymentEventFaults(boolean failAfterPublish, boolean crashBeforePublish) {
        this(failAfterPublish, crashBeforePublish, false, false);
    }

    @Autowired
    PaymentEventFaults(
            @Value("${faults.fail-after-publish:false}") boolean failAfterPublish,
            @Value("${faults.crash-before-publish:false}") boolean crashBeforePublish,
            @Value("${faults.fail-after-outbox:false}") boolean failAfterOutbox,
            @Value("${faults.relay-crash-after-send:false}") boolean relayCrashAfterSend
    ) {
        this.failAfterPublish = failAfterPublish;
        this.crashBeforePublish = crashBeforePublish;
        this.failAfterOutbox = failAfterOutbox;
        this.relayCrashAfterSend = relayCrashAfterSend;
    }

    void failAfterPublishIfEnabled() {
        if (failAfterPublish) {
            throw new IllegalStateException(
                    "Simulated failure after Kafka publish (faults.fail-after-publish=true)"
            );
        }
    }

    void crashBeforePublishIfEnabled() {
        if (crashBeforePublish) {
            log.error("Simulating abrupt JVM crash before Kafka publish (faults.crash-before-publish=true)");
            Runtime.getRuntime().halt(1);
        }
    }

    void failAfterOutboxIfEnabled() {
        if (failAfterOutbox) {
            throw new IllegalStateException(
                    "Simulated failure after outbox insert (faults.fail-after-outbox=true)"
            );
        }
    }

    void crashAfterSendIfEnabled() {
        if (relayCrashAfterSend) {
            log.error("Simulating abrupt JVM crash after outbox relay send (faults.relay-crash-after-send=true)");
            Runtime.getRuntime().halt(1);
        }
    }
}
