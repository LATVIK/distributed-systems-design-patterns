package com.acme.pay.payments.internal;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
class KafkaTopics {

    static final String PAYMENTS_EVENTS_TOPIC = "payments.events";
    static final String PAYMENTS_EVENTS_DLT_TOPIC = "payments.events.DLT";

    @Bean
    NewTopic paymentEvents() {
        return TopicBuilder.name(PAYMENTS_EVENTS_TOPIC)
                .partitions(3)
                .replicas(1)
                .build();
    }

    @Bean
    NewTopic paymentEventsDlt() {
        return TopicBuilder.name(PAYMENTS_EVENTS_DLT_TOPIC)
                .partitions(3)
                .replicas(1)
                .build();
    }
}
