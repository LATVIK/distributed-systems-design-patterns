package com.acme.pay;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Testcontainers
class PaymentPlatformApplicationTests {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void contextLoadsAndFlywayAppliesRemainingModuleSchemasWithoutReporting() {
        List<String> qualifiedTables = jdbcTemplate.queryForList(
                """
                SELECT table_schema || '.' || table_name
                FROM information_schema.tables
                WHERE table_type = 'BASE TABLE'
                  AND table_schema IN ('payments', 'fraud', 'ledger', 'reporting', 'notifications')
                """,
                String.class
        );

        assertThat(qualifiedTables).containsExactlyInAnyOrder(
                "payments.payments",
                "payments.payment_events",
                "payments.outbox",
                "fraud.fraud_decisions",
                "ledger.ledger_entries",
                "notifications.notification_log"
        );

        Integer reportingSchemaCount = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM information_schema.schemata
                WHERE schema_name = 'reporting'
                """,
                Integer.class
        );
        assertThat(reportingSchemaCount).isZero();
    }

    @Test
    void noCrossSchemaForeignKeysExist() {
        Integer crossSchemaFkCount = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM information_schema.table_constraints tc
                JOIN information_schema.referential_constraints rc
                  ON tc.constraint_schema = rc.constraint_schema
                 AND tc.constraint_name = rc.constraint_name
                JOIN information_schema.table_constraints uq
                  ON rc.unique_constraint_schema = uq.constraint_schema
                 AND rc.unique_constraint_name = uq.constraint_name
                WHERE tc.constraint_type = 'FOREIGN KEY'
                  AND tc.table_schema <> uq.table_schema
                """,
                Integer.class
        );

        assertThat(crossSchemaFkCount).isZero();
    }
}
