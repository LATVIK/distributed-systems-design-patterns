package com.acme.reporting;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.UUID;

@Service
public class StatsProjector {

    public static final String CONSUMER_NAME = "payment-events";

    private static final Logger log = LoggerFactory.getLogger(StatsProjector.class);

    private final DailyMerchantStatsRepository statsRepository;
    private final ProcessedEventRepository processedEvents;
    private final ConsumerOffsetRepository offsets;

    public StatsProjector(
            DailyMerchantStatsRepository statsRepository,
            ProcessedEventRepository processedEvents,
            ConsumerOffsetRepository offsets
    ) {
        this.statsRepository = statsRepository;
        this.processedEvents = processedEvents;
        this.offsets = offsets;
    }

    @Transactional
    public void apply(PaymentEventDto event) {
        Objects.requireNonNull(event, "event must not be null");
        Objects.requireNonNull(event.eventId(), "eventId must not be null");

        if (processedEvents.existsById(event.eventId())) {
            offsets.advance(CONSUMER_NAME, event.id());
            return;
        }

        LocalDate day = LocalDate.ofInstant(
                event.occurredAt() != null ? event.occurredAt() : Instant.now(),
                ZoneOffset.UTC
        );

        switch (event.eventType()) {
            case "PaymentCompleted" -> statsRepository.upsertCompleted(
                    UUID.randomUUID(),
                    event.merchantId(),
                    day,
                    event.amountMinor()
            );
            case "PaymentRefunded" -> statsRepository.upsertRefunded(
                    UUID.randomUUID(),
                    event.merchantId(),
                    day,
                    event.amountMinor()
            );
            case null, default -> log.warn(
                    "Ignoring unsupported event type '{}' for eventId={}",
                    event.eventType(),
                    event.eventId()
            );
        }

        processedEvents.save(new ProcessedEventEntity(event.eventId(), Instant.now()));
        offsets.advance(CONSUMER_NAME, event.id());
    }
}
