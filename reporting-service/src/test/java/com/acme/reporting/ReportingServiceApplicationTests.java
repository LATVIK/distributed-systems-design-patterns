package com.acme.reporting;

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

@SpringBootTest(properties = "feed.poller.enabled=false")
@Testcontainers
class ReportingServiceApplicationTests {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void contextLoadsAndFlywayInitializesPublicSchemaTables() {
        List<String> tables = jdbcTemplate.queryForList(
                """
                SELECT table_name
                FROM information_schema.tables
                WHERE table_type = 'BASE TABLE'
                  AND table_schema = 'public'
                  AND table_name IN ('daily_merchant_stats', 'consumer_offset', 'processed_events')
                """,
                String.class
        );

        assertThat(tables).containsExactlyInAnyOrder(
                "daily_merchant_stats",
                "consumer_offset",
                "processed_events"
        );

        Long initialOffset = jdbcTemplate.queryForObject(
                "SELECT last_id FROM consumer_offset WHERE consumer = 'payment-events'",
                Long.class
        );
        assertThat(initialOffset).isZero();
    }
}
