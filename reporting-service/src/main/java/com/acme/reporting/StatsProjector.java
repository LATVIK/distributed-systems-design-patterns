package com.acme.reporting;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.UUID;

@Service
public class StatsProjector {

    private static final Logger log = LoggerFactory.getLogger(StatsProjector.class);

    private final JdbcTemplate jdbc;
    private final DailyMerchantStatsRepository statsRepository;

    public StatsProjector(JdbcTemplate jdbc, DailyMerchantStatsRepository statsRepository) {
        this.jdbc = jdbc;
        this.statsRepository = statsRepository;
    }

    @Transactional
    public void apply(UUID eventId, PaymentEventDto event) {
        Objects.requireNonNull(eventId, "eventId must not be null");
        Objects.requireNonNull(event, "event must not be null");

        int inserted = jdbc.update(
                "INSERT INTO processed_events(event_id) VALUES (?) ON CONFLICT DO NOTHING",
                eventId
        );
        if (inserted == 0) {
            log.info("duplicate {} skipped", eventId);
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
                    eventId
            );
        }
    }
}
