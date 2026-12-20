package com.acme.reporting;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(properties = {
        "spring.kafka.admin.auto-create=true",
        "spring.kafka.listener.auto-startup=true"
})
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ReportingIdempotencyIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    static KafkaContainer kafka = new KafkaContainer(DockerImageName.parse("apache/kafka:4.0.0"))
            .withCreateContainerCmdModifier(cmd -> cmd.withUser("0:0"));

    @DynamicPropertySource
    static void kafkaProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", kafka::getBootstrapServers);
    }

    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private DailyMerchantStatsRepository statsRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void duplicateEventIdIsProcessedOnceAndSkippedOnRedelivery(CapturedOutput output) throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();
        String merchantId = "m-idem-" + UUID.randomUUID();
        Instant occurredAt = Instant.parse("2026-12-20T12:00:00Z");
        LocalDate day = LocalDate.of(2026, 12, 20);

        String payload = objectMapper.writeValueAsString(new PaymentEventDto(
                eventId,
                "PaymentCompleted",
                paymentId,
                merchantId,
                3500L,
                "UAH",
                occurredAt,
                1
        ));

        for (int i = 0; i < 2; i++) {
            ProducerRecord<String, String> record = new ProducerRecord<>(
                    KafkaConfig.PAYMENTS_EVENTS_TOPIC,
                    paymentId.toString(),
                    payload
            );
            record.headers().add("event_id", eventId.toString().getBytes(StandardCharsets.UTF_8));
            record.headers().add("event_type", "PaymentCompleted".getBytes(StandardCharsets.UTF_8));
            kafkaTemplate.send(record).get();
        }

        await().atMost(Duration.ofSeconds(15))
                .pollInterval(Duration.ofMillis(100))
                .untilAsserted(() -> {
                    DailyMerchantStatsEntity stats = statsRepository.findByMerchantIdAndDay(merchantId, day)
                            .orElse(null);
                    assertThat(stats).isNotNull();
                    assertThat(stats.getPaymentsCount()).isEqualTo(1L);
                    assertThat(stats.getCompletedAmountMinor()).isEqualTo(3500L);
                    assertThat(stats.getRefundedAmountMinor()).isZero();
                    assertThat(output.getAll()).contains("duplicate " + eventId + " skipped");
                });

        Integer processedRows = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM processed_events WHERE event_id = ?",
                Integer.class,
                eventId
        );
        assertThat(processedRows).isEqualTo(1);
    }
}
