package com.acme.reporting;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "feed.poller.enabled", havingValue = "true", matchIfMissing = true)
class SchedulingConfig {
}
