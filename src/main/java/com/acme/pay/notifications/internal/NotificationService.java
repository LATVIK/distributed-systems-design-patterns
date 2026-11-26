package com.acme.pay.notifications.internal;

import com.acme.pay.notifications.NotificationApi;
import com.acme.pay.shared.MerchantId;
import com.acme.pay.shared.Money;
import com.acme.pay.shared.PaymentId;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Service
public class NotificationService implements NotificationApi {

    private final NotificationLogRepository notificationLogRepository;
    private final ObjectMapper objectMapper;

    public NotificationService(
            NotificationLogRepository notificationLogRepository,
            ObjectMapper objectMapper
    ) {
        this.notificationLogRepository = notificationLogRepository;
        this.objectMapper = objectMapper;
    }

    @Override
    public void notifyPaymentCompleted(PaymentId paymentId, MerchantId merchantId, Money amount, String providerRef) {
        saveNotification(paymentId, merchantId, amount, "COMPLETED", providerRef, "PAYMENT_COMPLETED");
    }

    @Override
    public void notifyPaymentRefunded(PaymentId paymentId, MerchantId merchantId, Money amount, String providerRef) {
        saveNotification(paymentId, merchantId, amount, "REFUNDED", providerRef, "PAYMENT_REFUNDED");
    }

    private void saveNotification(
            PaymentId paymentId,
            MerchantId merchantId,
            Money amount,
            String status,
            String providerRef,
            String eventType
    ) {
        Map<String, Object> payloadMap = new LinkedHashMap<>();
        payloadMap.put("paymentId", paymentId.value().toString());
        payloadMap.put("merchantId", merchantId.value());
        payloadMap.put("amountMinor", amount.amountMinor());
        payloadMap.put("currency", amount.currency());
        payloadMap.put("status", status);
        payloadMap.put("providerRef", providerRef);

        String payloadJson;
        try {
            payloadJson = objectMapper.writeValueAsString(payloadMap);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize notification payload", ex);
        }

        NotificationLogEntity notification = new NotificationLogEntity(
                UUID.randomUUID(),
                paymentId.value(),
                eventType,
                payloadJson,
                Instant.now()
        );
        notificationLogRepository.save(notification);
    }
}
