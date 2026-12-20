package com.acme.pay.payments.internal;

import org.springframework.boot.autoconfigure.condition.AllNestedConditions;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

class OutboxPollingCondition extends AllNestedConditions {

    OutboxPollingCondition() {
        super(ConfigurationPhase.REGISTER_BEAN);
    }

    @ConditionalOnProperty(name = "events.mode", havingValue = "outbox")
    static class OutboxMode {
    }

    @ConditionalOnProperty(name = "events.relay", havingValue = "polling", matchIfMissing = true)
    static class PollingRelay {
    }
}
