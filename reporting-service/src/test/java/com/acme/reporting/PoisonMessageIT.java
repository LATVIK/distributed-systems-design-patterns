package com.acme.reporting;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(properties = {
        "spring.kafka.admin.auto-create=true",
        "spring.kafka.listener.auto-startup=true"
})
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PoisonMessageIT {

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

    @Test
    void invalidJsonIsSentToDltAndSubsequentValidMessageOnSamePartitionIsProcessed() throws Exception {
        String samePartitionKey = "p-poison-" + UUID.randomUUID();
        UUID poisonEventId = UUID.randomUUID();

        ProducerRecord<String, String> poison = new ProducerRecord<>(
                KafkaConfig.PAYMENTS_EVENTS_TOPIC,
                samePartitionKey,
                "{not json"
        );
        poison.headers().add("event_id", poisonEventId.toString().getBytes(StandardCharsets.UTF_8));
        SendResult<String, String> poisonSendResult = kafkaTemplate.send(poison).get();
        int partition = poisonSendResult.getRecordMetadata().partition();

        UUID validEventId = UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();
        String merchantId = "m-poison-ok-" + UUID.randomUUID();
        Instant occurredAt = Instant.parse("2026-12-20T12:30:00Z");
        LocalDate day = LocalDate.of(2026, 12, 20);

        String validPayload = objectMapper.writeValueAsString(new PaymentEventDto(
                validEventId,
                "PaymentCompleted",
                paymentId,
                merchantId,
                4200L,
                "UAH",
                occurredAt,
                1
        ));
        ProducerRecord<String, String> valid = new ProducerRecord<>(
                KafkaConfig.PAYMENTS_EVENTS_TOPIC,
                samePartitionKey,
                validPayload
        );
        valid.headers().add("event_id", validEventId.toString().getBytes(StandardCharsets.UTF_8));
        valid.headers().add("event_type", "PaymentCompleted".getBytes(StandardCharsets.UTF_8));
        SendResult<String, String> validSendResult = kafkaTemplate.send(valid).get();
        assertThat(validSendResult.getRecordMetadata().partition()).isEqualTo(partition);

        try (KafkaConsumer<String, String> dltConsumer = createDltConsumer()) {
            dltConsumer.subscribe(List.of(KafkaConfig.PAYMENTS_EVENTS_DLT_TOPIC));
            List<ConsumerRecord<String, String>> matchedDlt = new ArrayList<>();

            await().atMost(Duration.ofSeconds(15))
                    .pollInterval(Duration.ofMillis(100))
                    .untilAsserted(() -> {
                        ConsumerRecords<String, String> polled = dltConsumer.poll(Duration.ofMillis(200));
                        for (ConsumerRecord<String, String> rec : polled) {
                            if (samePartitionKey.equals(rec.key())) {
                                matchedDlt.add(rec);
                            }
                        }
                        assertThat(matchedDlt).hasSize(1);
                    });

            ConsumerRecord<String, String> dltRecord = matchedDlt.getFirst();
            assertThat(dltRecord.value()).isEqualTo("{not json");
            assertThat(dltRecord.partition()).isEqualTo(partition);
        }

        await().atMost(Duration.ofSeconds(15))
                .pollInterval(Duration.ofMillis(100))
                .untilAsserted(() -> {
                    DailyMerchantStatsEntity stats = statsRepository.findByMerchantIdAndDay(merchantId, day)
                            .orElse(null);
                    assertThat(stats).isNotNull();
                    assertThat(stats.getPaymentsCount()).isEqualTo(1L);
                    assertThat(stats.getCompletedAmountMinor()).isEqualTo(4200L);
                });
    }

    @Test
    void missingEventIdHeaderIsSentToDltWithoutBlockingSubsequentEvents() throws Exception {
        String samePartitionKey = "p-no-hdr-" + UUID.randomUUID();
        ProducerRecord<String, String> missingHeader = new ProducerRecord<>(
                KafkaConfig.PAYMENTS_EVENTS_TOPIC,
                samePartitionKey,
                "{\"eventType\":\"PaymentCompleted\"}"
        );
        int partition = kafkaTemplate.send(missingHeader).get().getRecordMetadata().partition();

        UUID validEventId = UUID.randomUUID();
        String merchantId = "m-hdr-ok-" + UUID.randomUUID();
        Instant occurredAt = Instant.parse("2026-12-20T13:00:00Z");
        LocalDate day = LocalDate.of(2026, 12, 20);

        String validPayload = objectMapper.writeValueAsString(new PaymentEventDto(
                validEventId,
                "PaymentCompleted",
                UUID.randomUUID(),
                merchantId,
                1900L,
                "UAH",
                occurredAt,
                1
        ));
        ProducerRecord<String, String> valid = new ProducerRecord<>(
                KafkaConfig.PAYMENTS_EVENTS_TOPIC,
                samePartitionKey,
                validPayload
        );
        valid.headers().add("event_id", validEventId.toString().getBytes(StandardCharsets.UTF_8));
        kafkaTemplate.send(valid).get();

        try (KafkaConsumer<String, String> dltConsumer = createDltConsumer()) {
            dltConsumer.subscribe(List.of(KafkaConfig.PAYMENTS_EVENTS_DLT_TOPIC));
            List<ConsumerRecord<String, String>> matchedDlt = new ArrayList<>();

            await().atMost(Duration.ofSeconds(15))
                    .pollInterval(Duration.ofMillis(100))
                    .untilAsserted(() -> {
                        ConsumerRecords<String, String> polled = dltConsumer.poll(Duration.ofMillis(200));
                        for (ConsumerRecord<String, String> rec : polled) {
                            if (samePartitionKey.equals(rec.key())) {
                                matchedDlt.add(rec);
                            }
                        }
                        assertThat(matchedDlt).hasSize(1);
                    });

            assertThat(matchedDlt.getFirst().partition()).isEqualTo(partition);
        }

        await().atMost(Duration.ofSeconds(15))
                .pollInterval(Duration.ofMillis(100))
                .untilAsserted(() -> {
                    DailyMerchantStatsEntity stats = statsRepository.findByMerchantIdAndDay(merchantId, day)
                            .orElse(null);
                    assertThat(stats).isNotNull();
                    assertThat(stats.getPaymentsCount()).isEqualTo(1L);
                    assertThat(stats.getCompletedAmountMinor()).isEqualTo(1900L);
                });
    }

    private KafkaConsumer<String, String> createDltConsumer() {
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "poison-dlt-it-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        return new KafkaConsumer<>(props);
    }
}
