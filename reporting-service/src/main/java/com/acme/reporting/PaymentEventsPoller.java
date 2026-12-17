package com.acme.reporting;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;

import java.util.List;

@Component
@ConditionalOnProperty(name = "feed.poller.enabled", havingValue = "true", matchIfMissing = true)
public class PaymentEventsPoller {

    static final int BATCH_SIZE = 100;

    private static final Logger log = LoggerFactory.getLogger(PaymentEventsPoller.class);

    private final ConsumerOffsetRepository offsets;
    private final FeedClient feedClient;
    private final StatsProjector projector;

    public PaymentEventsPoller(
            ConsumerOffsetRepository offsets,
            FeedClient feedClient,
            StatsProjector projector
    ) {
        this.offsets = offsets;
        this.feedClient = feedClient;
        this.projector = projector;
    }

    @Scheduled(fixedDelayString = "${feed.poll-interval-ms:500}")
    public void poll() {
        try {
            while (true) {
                long after = offsets.lastId(StatsProjector.CONSUMER_NAME);
                List<PaymentEventDto> batch = feedClient.fetch(after, BATCH_SIZE);
                if (batch.isEmpty()) {
                    break;
                }
                for (PaymentEventDto event : batch) {
                    projector.apply(event);
                }
                log.debug("Applied {} payment event(s) ending at id={}", batch.size(), batch.getLast().id());
                if (batch.size() < BATCH_SIZE) {
                    break;
                }
            }
        } catch (RestClientException ex) {
            log.warn("Unable to poll payment events feed from payments-app: {}", ex.getMessage());
        } catch (RuntimeException ex) {
            log.error("Failed to process payment events batch", ex);
        }
    }
}
