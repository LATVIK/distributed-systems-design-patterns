package com.acme.pay.ledger.internal;

import com.acme.pay.ledger.LedgerApi;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * Branch by Abstraction wiring selecting local in-process ledger or remote HTTP ledger-service.
 */
@Configuration
class LedgerWiring {

    private static final Logger log = LoggerFactory.getLogger(LedgerWiring.class);

    @Bean
    @ConditionalOnProperty(name = "ledger.mode", havingValue = "local")
    LedgerApi localLedger(LedgerEntryRepository ledgerEntryRepository) {
        log.info("Wiring LedgerApi in LOCAL mode (in-process LedgerService)");
        return new LedgerService(ledgerEntryRepository);
    }

    @Bean
    @ConditionalOnProperty(name = "ledger.mode", havingValue = "remote", matchIfMissing = true)
    LedgerApi remoteLedger(
            RestClient.Builder http,
            @Value("${ledger.base-url:http://localhost:8082}") String baseUrl
    ) {
        String normalizedBaseUrl = normalizeBaseUrl(baseUrl);
        log.info("Wiring LedgerApi in REMOTE mode (HttpLedgerClient -> {})", normalizedBaseUrl);
        return new HttpLedgerClient(http.baseUrl(normalizedBaseUrl).build());
    }

    private static String normalizeBaseUrl(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return "http://localhost:8082";
        }
        String trimmed = baseUrl.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }
}
