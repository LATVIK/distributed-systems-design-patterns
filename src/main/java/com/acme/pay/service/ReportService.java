package com.acme.pay.service;

import com.acme.pay.entity.DailyMerchantStatsEntity;
import com.acme.pay.entity.PaymentEntity;
import com.acme.pay.repository.DailyMerchantStatsRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;

@Service
public class ReportService {

    private final DailyMerchantStatsRepository dailyMerchantStatsRepository;

    public ReportService(DailyMerchantStatsRepository dailyMerchantStatsRepository) {
        this.dailyMerchantStatsRepository = dailyMerchantStatsRepository;
    }

    public void onPaymentCompleted(PaymentEntity payment) {
        LocalDate day = LocalDate.ofInstant(
                payment.getCreatedAt() != null ? payment.getCreatedAt() : Instant.now(),
                ZoneOffset.UTC
        );
        dailyMerchantStatsRepository.upsertCompleted(
                UUID.randomUUID(),
                payment.getMerchantId(),
                day,
                payment.getAmountMinor()
        );
    }

    public void onPaymentRefunded(PaymentEntity payment) {
        LocalDate day = LocalDate.ofInstant(
                payment.getUpdatedAt() != null ? payment.getUpdatedAt() : Instant.now(),
                ZoneOffset.UTC
        );
        dailyMerchantStatsRepository.upsertRefunded(
                UUID.randomUUID(),
                payment.getMerchantId(),
                day,
                payment.getAmountMinor()
        );
    }

    @Transactional(readOnly = true)
    public DailyMerchantStatsEntity getDailyReport(String merchantId, LocalDate day) {
        return dailyMerchantStatsRepository.findByMerchantIdAndDay(merchantId, day)
                .orElseGet(() -> new DailyMerchantStatsEntity(
                        null,
                        merchantId,
                        day,
                        0L,
                        0L,
                        0L
                ));
    }
}
