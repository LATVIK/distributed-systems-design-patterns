package com.acme.reporting;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;

@Component
public class FeedClient {

    private static final ParameterizedTypeReference<List<PaymentEventDto>> FEED_RESPONSE_TYPE =
            new ParameterizedTypeReference<>() {};

    private final RestClient restClient;

    public FeedClient(
            RestClient.Builder restClientBuilder,
            @Value("${payments.base-url:http://localhost:8080}") String baseUrl
    ) {
        this.restClient = restClientBuilder.baseUrl(baseUrl).build();
    }

    public List<PaymentEventDto> fetch(long after, int limit) {
        List<PaymentEventDto> batch = restClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/internal/feed/payment-events")
                        .queryParam("after", after)
                        .queryParam("limit", limit)
                        .build())
                .retrieve()
                .body(FEED_RESPONSE_TYPE);
        return batch != null ? batch : List.of();
    }
}
