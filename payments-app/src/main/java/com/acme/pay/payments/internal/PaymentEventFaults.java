package com.acme.pay.payments.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class PaymentEventFaults {

    private static final Logger log = LoggerFactory.getLogger(PaymentEventFaults.class);

    private final boolean failAfterPublish;
    private final boolean crashBeforePublish;

    PaymentEventFaults(
            @Value("${faults.fail-after-publish:false}") boolean failAfterPublish,
            @Value("${faults.crash-before-publish:false}") boolean crashBeforePublish
    ) {
        this.failAfterPublish = failAfterPublish;
        this.crashBeforePublish = crashBeforePublish;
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
}
