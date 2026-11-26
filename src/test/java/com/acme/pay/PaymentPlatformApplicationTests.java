package com.acme.pay;

import com.acme.pay.entity.DailyMerchantStatsEntity;
import com.acme.pay.entity.FraudDecisionEntity;
import com.acme.pay.entity.FraudDecisionType;
import com.acme.pay.entity.LedgerAccount;
import com.acme.pay.entity.LedgerDirection;
import com.acme.pay.entity.LedgerEntryEntity;
import com.acme.pay.entity.NotificationLogEntity;
import com.acme.pay.entity.PaymentEntity;
import com.acme.pay.entity.PaymentStatus;
import com.acme.pay.repository.DailyMerchantStatsRepository;
import com.acme.pay.repository.FraudDecisionRepository;
import com.acme.pay.repository.LedgerEntryRepository;
import com.acme.pay.repository.NotificationLogRepository;
import com.acme.pay.repository.PaymentRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Testcontainers
class PaymentPlatformApplicationTests {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private FraudDecisionRepository fraudDecisionRepository;

    @Autowired
    private LedgerEntryRepository ledgerEntryRepository;

    @Autowired
    private NotificationLogRepository notificationLogRepository;

    @Autowired
    private DailyMerchantStatsRepository dailyMerchantStatsRepository;

    @Test
    void contextLoadsAndFlywayAppliesV1Schema() {
        List<String> tables = jdbcTemplate.queryForList(
                """
                SELECT table_name
                FROM information_schema.tables
                WHERE table_schema = 'public'
                  AND table_type = 'BASE TABLE'
                """,
                String.class
        );

        assertThat(tables).contains(
                "payments",
                "fraud_decisions",
                "ledger_entries",
                "notification_log",
                "daily_merchant_stats",
                "flyway_schema_history"
        );
    }

    @Test
    @Transactional
    void repositoriesPersistAllFiveEntities() {
        Instant now = Instant.now();
        PaymentEntity payment = paymentRepository.saveAndFlush(new PaymentEntity(
                UUID.randomUUID(),
                "m-smoke",
                2500L,
                "UAH",
                "tok_ok",
                PaymentStatus.NEW,
                now,
                now
        ));

        fraudDecisionRepository.saveAndFlush(new FraudDecisionEntity(
                UUID.randomUUID(),
                payment,
                FraudDecisionType.ACCEPT,
                null,
                now
        ));

        ledgerEntryRepository.saveAndFlush(new LedgerEntryEntity(
                UUID.randomUUID(),
                payment,
                LedgerAccount.PLATFORM_CLEARING,
                LedgerDirection.DEBIT,
                2500L,
                "UAH",
                now
        ));

        ledgerEntryRepository.saveAndFlush(new LedgerEntryEntity(
                UUID.randomUUID(),
                payment,
                LedgerAccount.MERCHANT,
                LedgerDirection.CREDIT,
                2500L,
                "UAH",
                now
        ));

        notificationLogRepository.saveAndFlush(new NotificationLogEntity(
                UUID.randomUUID(),
                payment,
                "PAYMENT_COMPLETED",
                "{\"paymentId\":\"" + payment.getId() + "\"}",
                now
        ));

        LocalDate today = LocalDate.of(2026, 11, 26);
        dailyMerchantStatsRepository.saveAndFlush(new DailyMerchantStatsEntity(
                UUID.randomUUID(),
                "m-smoke",
                today,
                1L,
                2500L,
                0L
        ));

        assertThat(paymentRepository.findById(payment.getId())).isPresent();
        assertThat(fraudDecisionRepository.findByPaymentId(payment.getId())).hasSize(1);
        assertThat(ledgerEntryRepository.findByPaymentId(payment.getId())).hasSize(2);
        assertThat(notificationLogRepository.findByPaymentId(payment.getId())).hasSize(1);
        assertThat(dailyMerchantStatsRepository.findByMerchantIdAndDay("m-smoke", today)).isPresent();
    }
}
