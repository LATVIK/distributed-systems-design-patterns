package com.acme.reporting;

import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class PaymentEventsPollerTest {

    @Test
    void pollsFeedWithLastOffsetAndAppliesEventsInOrder() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        FeedClient feedClient = new FeedClient(builder, "http://localhost:8080");
        ConsumerOffsetRepository offsets = mock(ConsumerOffsetRepository.class);
        StatsProjector projector = mock(StatsProjector.class);
        PaymentEventsPoller poller = new PaymentEventsPoller(offsets, feedClient, projector);

        when(offsets.lastId(StatsProjector.CONSUMER_NAME)).thenReturn(0L);

        String responseBody = """
                [
                  {
                    "id": 1,
                    "eventId": "11111111-1111-1111-1111-111111111111",
                    "eventType": "PaymentCompleted",
                    "paymentId": "22222222-2222-2222-2222-222222222222",
                    "merchantId": "m-1",
                    "amountMinor": 2500,
                    "currency": "UAH",
                    "occurredAt": "2026-12-17T10:00:00Z",
                    "schemaVersion": 1,
                    "unknownFutureField": "ignored"
                  },
                  {
                    "id": 2,
                    "eventId": "33333333-3333-3333-3333-333333333333",
                    "eventType": "PaymentRefunded",
                    "paymentId": "22222222-2222-2222-2222-222222222222",
                    "merchantId": "m-1",
                    "amountMinor": 2500,
                    "currency": "UAH",
                    "occurredAt": "2026-12-17T10:05:00Z",
                    "schemaVersion": 1
                  }
                ]
                """;

        server.expect(requestTo("http://localhost:8080/internal/feed/payment-events?after=0&limit=100"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(responseBody, MediaType.APPLICATION_JSON));

        poller.poll();

        server.verify();
        InOrder order = inOrder(projector);
        order.verify(projector).apply(new PaymentEventDto(
                1L,
                UUID.fromString("11111111-1111-1111-1111-111111111111"),
                "PaymentCompleted",
                UUID.fromString("22222222-2222-2222-2222-222222222222"),
                "m-1",
                2500L,
                "UAH",
                Instant.parse("2026-12-17T10:00:00Z"),
                1
        ));
        order.verify(projector).apply(new PaymentEventDto(
                2L,
                UUID.fromString("33333333-3333-3333-3333-333333333333"),
                "PaymentRefunded",
                UUID.fromString("22222222-2222-2222-2222-222222222222"),
                "m-1",
                2500L,
                "UAH",
                Instant.parse("2026-12-17T10:05:00Z"),
                1
        ));
    }

    @Test
    void doesNotThrowWhenFeedEndpointIsUnavailable() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        FeedClient feedClient = new FeedClient(builder, "http://localhost:8080");
        ConsumerOffsetRepository offsets = mock(ConsumerOffsetRepository.class);
        StatsProjector projector = mock(StatsProjector.class);
        PaymentEventsPoller poller = new PaymentEventsPoller(offsets, feedClient, projector);

        when(offsets.lastId(StatsProjector.CONSUMER_NAME)).thenReturn(5L);

        server.expect(requestTo("http://localhost:8080/internal/feed/payment-events?after=5&limit=100"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        poller.poll();

        server.verify();
        verify(projector, never()).apply(any());
    }
}
