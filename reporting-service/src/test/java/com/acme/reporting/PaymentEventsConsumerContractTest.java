package com.acme.reporting;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "feed.poller.enabled=false"
)
@Testcontainers
class PaymentEventsConsumerContractTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private StatsProjector statsProjector;

    @Autowired
    private DailyMerchantStatsRepository statsRepository;

    @Autowired
    private ProcessedEventRepository processedEvents;

    @Autowired
    private ConsumerOffsetRepository offsets;

    @Autowired
    private TestRestTemplate restTemplate;

    @Test
    void deserializesContractsWithTolerantReaderProjectsStatsIdempotentlyAndServesDailyReport() throws Exception {
        String completedJson = readContract("v1-payment-completed.json");
        String refundedJson = readContract("v1-payment-refunded.json");

        PaymentEventDto completed = objectMapper.readValue(completedJson, PaymentEventDto.class);
        PaymentEventDto refunded = objectMapper.readValue(refundedJson, PaymentEventDto.class);

        assertThat(completed.id()).isEqualTo(1L);
        assertThat(completed.eventId()).isEqualTo(UUID.fromString("11111111-1111-1111-1111-111111111111"));
        assertThat(completed.eventType()).isEqualTo("PaymentCompleted");
        assertThat(completed.paymentId()).isEqualTo(UUID.fromString("22222222-2222-2222-2222-222222222222"));
        assertThat(completed.merchantId()).isEqualTo("m-1");
        assertThat(completed.amountMinor()).isEqualTo(2500L);
        assertThat(completed.currency()).isEqualTo("UAH");
        assertThat(completed.occurredAt()).isEqualTo(Instant.parse("2026-12-17T10:00:00Z"));
        assertThat(completed.schemaVersion()).isEqualTo(1);

        assertThat(refunded.id()).isEqualTo(2L);
        assertThat(refunded.eventId()).isEqualTo(UUID.fromString("33333333-3333-3333-3333-333333333333"));
        assertThat(refunded.eventType()).isEqualTo("PaymentRefunded");

        // Tolerant reader: unknown future fields in producer payload must not break deserialization.
        ObjectNode extendedJson = (ObjectNode) objectMapper.readTree(completedJson);
        extendedJson.put("producerTraceId", "trace-v2-ignored");
        extendedJson.putObject("futureMetadata").put("region", "eu-central-1");
        PaymentEventDto tolerantCopy = objectMapper.readValue(
                objectMapper.writeValueAsString(extendedJson),
                PaymentEventDto.class
        );
        assertThat(tolerantCopy).isEqualTo(completed);

        statsProjector.apply(completed);
        statsProjector.apply(refunded);

        LocalDate eventDayUtc = LocalDate.of(2026, 12, 17);
        DailyMerchantStatsEntity stats = statsRepository.findByMerchantIdAndDay("m-1", eventDayUtc).orElseThrow();
        assertThat(stats.getPaymentsCount()).isEqualTo(1L);
        assertThat(stats.getCompletedAmountMinor()).isEqualTo(2500L);
        assertThat(stats.getRefundedAmountMinor()).isEqualTo(2500L);

        assertThat(processedEvents.existsById(completed.eventId())).isTrue();
        assertThat(processedEvents.existsById(refunded.eventId())).isTrue();
        assertThat(offsets.lastId(StatsProjector.CONSUMER_NAME)).isEqualTo(2L);

        ResponseEntity<DailyReportResponse> reportResponse = restTemplate.getForEntity(
                "/api/reports/daily?merchantId={merchantId}&date={date}",
                DailyReportResponse.class,
                "m-1",
                eventDayUtc
        );
        assertThat(reportResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(reportResponse.getBody()).isEqualTo(
                new DailyReportResponse("m-1", eventDayUtc, 1L, 2500L, 2500L)
        );

        // Duplicate replay must be idempotent and never move consumer_offset backward.
        statsProjector.apply(completed);
        statsProjector.apply(refunded);

        DailyMerchantStatsEntity afterReplay = statsRepository.findByMerchantIdAndDay("m-1", eventDayUtc).orElseThrow();
        assertThat(afterReplay.getPaymentsCount()).isEqualTo(1L);
        assertThat(afterReplay.getCompletedAmountMinor()).isEqualTo(2500L);
        assertThat(afterReplay.getRefundedAmountMinor()).isEqualTo(2500L);
        assertThat(offsets.lastId(StatsProjector.CONSUMER_NAME)).isEqualTo(2L);
    }

    @Test
    void dailyReportEndpointReturnsZerosForUnknownMerchantAndValidatesQueryParams() {
        String unknownMerchant = "m-empty-" + UUID.randomUUID();
        LocalDate todayUtc = LocalDate.now(ZoneOffset.UTC);

        ResponseEntity<DailyReportResponse> emptyReport = restTemplate.getForEntity(
                "/api/reports/daily?merchantId={merchantId}",
                DailyReportResponse.class,
                unknownMerchant
        );
        assertThat(emptyReport.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(emptyReport.getBody()).isEqualTo(
                new DailyReportResponse(unknownMerchant, todayUtc, 0L, 0L, 0L)
        );

        ResponseEntity<String> blankMerchant = restTemplate.getForEntity(
                "/api/reports/daily?merchantId={merchantId}",
                String.class,
                "   "
        );
        assertThat(blankMerchant.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        ResponseEntity<String> invalidDate = restTemplate.getForEntity(
                "/api/reports/daily?merchantId=m-1&date=not-a-date",
                String.class
        );
        assertThat(invalidDate.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        ResponseEntity<String> missingMerchant = restTemplate.getForEntity(
                "/api/reports/daily",
                String.class
        );
        assertThat(missingMerchant.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    private static String readContract(String fileName) throws IOException {
        Path fromModule = Path.of("..", "contracts", "payment-events", fileName);
        if (Files.exists(fromModule)) {
            return Files.readString(fromModule);
        }
        Path fromRoot = Path.of("contracts", "payment-events", fileName);
        return Files.readString(fromRoot);
    }
}
