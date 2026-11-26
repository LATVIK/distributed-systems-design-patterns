package com.acme.pay.reporting.internal;

import com.acme.pay.reporting.DailyReportView;
import com.acme.pay.reporting.ReportingApi;
import com.acme.pay.shared.MerchantId;
import com.acme.pay.shared.Money;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;

@Service
public class ReportService implements ReportingApi {

    private final DailyMerchantStatsRepository dailyMerchantStatsRepository;

    public ReportService(DailyMerchantStatsRepository dailyMerchantStatsRepository) {
        this.dailyMerchantStatsRepository = dailyMerchantStatsRepository;
    }

    @Transactional
    public void recordPaymentCompleted(MerchantId merchantId, Money amount, Instant completedAt) {
        LocalDate day = LocalDate.ofInstant(
                completedAt != null ? completedAt : Instant.now(),
                ZoneOffset.UTC
        );
        dailyMerchantStatsRepository.upsertCompleted(
                UUID.randomUUID(),
                merchantId.value(),
                day,
                amount.amountMinor()
        );
    }

    @Transactional
    public void recordPaymentRefunded(MerchantId merchantId, Money amount, Instant refundedAt) {
        LocalDate day = LocalDate.ofInstant(
                refundedAt != null ? refundedAt : Instant.now(),
                ZoneOffset.UTC
        );
        dailyMerchantStatsRepository.upsertRefunded(
                UUID.randomUUID(),
                merchantId.value(),
                day,
                amount.amountMinor()
        );
    }

    @Override
    @Transactional(readOnly = true)
    public DailyReportView dailyReport(MerchantId merchantId, LocalDate date) {
        return dailyMerchantStatsRepository.findByMerchantIdAndDay(merchantId.value(), date)
                .map(stats -> new DailyReportView(
                        stats.getMerchantId(),
                        stats.getDay(),
                        stats.getPaymentsCount(),
                        stats.getCompletedAmountMinor(),
                        stats.getRefundedAmountMinor()
                ))
                .orElseGet(() -> new DailyReportView(
                        merchantId.value(),
                        date,
                        0L,
                        0L,
                        0L
                ));
    }
}
