package com.acme.pay.payments.internal;

import jakarta.validation.constraints.Min;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

@Validated
@RestController
@RequestMapping("/internal/feed")
public class PaymentEventFeedController {

    private static final int MAX_LIMIT = 500;

    private final PaymentEventRepository eventRepository;
    private final Duration safetyLag;

    public PaymentEventFeedController(
            PaymentEventRepository eventRepository,
            @Value("${payments.feed.safety-lag:2s}") Duration safetyLag
    ) {
        this.eventRepository = eventRepository;
        this.safetyLag = safetyLag.isNegative() ? Duration.ZERO : safetyLag;
    }

    @GetMapping("/payment-events")
    public List<PaymentEventDto> feed(
            @RequestParam(defaultValue = "0")
            @Min(value = 0, message = "after must be >= 0")
            long after,
            @RequestParam(defaultValue = "100") int limit
    ) {
        int effectiveLimit = Math.max(1, Math.min(limit, MAX_LIMIT));
        // Only expose events older than the safety lag to mitigate BIGSERIAL out-of-order commit gaps.
        Instant cutoff = Instant.now().minus(safetyLag);
        return eventRepository.findByIdGreaterThanAndOccurredAtBeforeOrderByIdAsc(
                        after,
                        cutoff,
                        PageRequest.of(0, effectiveLimit)
                )
                .stream()
                .map(PaymentEventDto::from)
                .toList();
    }
}
