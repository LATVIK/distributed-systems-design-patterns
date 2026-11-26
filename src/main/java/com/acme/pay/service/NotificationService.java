package com.acme.pay.service;

import com.acme.pay.entity.NotificationLogEntity;
import com.acme.pay.entity.PaymentEntity;
import com.acme.pay.repository.NotificationLogRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Service
public class NotificationService {

    private final NotificationLogRepository notificationLogRepository;
    private final ObjectMapper objectMapper;

    public NotificationService(
            NotificationLogRepository notificationLogRepository,
            ObjectMapper objectMapper
    ) {
        this.notificationLogRepository = notificationLogRepository;
        this.objectMapper = objectMapper;
    }

    public NotificationLogEntity notifyMerchant(PaymentEntity payment) {
        return notifyMerchant(payment, "PAYMENT_COMPLETED");
    }

    public NotificationLogEntity notifyMerchant(PaymentEntity payment, String eventType) {
        Map<String, Object> payloadMap = new LinkedHashMap<>();
        payloadMap.put("paymentId", payment.getId().toString());
        payloadMap.put("merchantId", payment.getMerchantId());
        payloadMap.put("amountMinor", payment.getAmountMinor());
        payloadMap.put("currency", payment.getCurrency());
        payloadMap.put("status", payment.getStatus().name());
        payloadMap.put("providerRef", payment.getProviderRef());

        String payloadJson;
        try {
            payloadJson = objectMapper.writeValueAsString(payloadMap);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize notification payload", ex);
        }

        NotificationLogEntity notification = new NotificationLogEntity(
                UUID.randomUUID(),
                payment,
                eventType,
                payloadJson,
                Instant.now()
        );
        return notificationLogRepository.save(notification);
    }
}
