package com.acme.reporting;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;

@Service
public class ReportService {

    private final DailyMerchantStatsRepository dailyMerchantStatsRepository;

    public ReportService(DailyMerchantStatsRepository dailyMerchantStatsRepository) {
        this.dailyMerchantStatsRepository = dailyMerchantStatsRepository;
    }

    @Transactional(readOnly = true)
    public DailyReportResponse dailyReport(String merchantId, LocalDate date) {
        if (merchantId == null || merchantId.isBlank()) {
            throw new IllegalArgumentException("merchantId must not be blank");
        }
        return dailyMerchantStatsRepository.findByMerchantIdAndDay(merchantId, date)
                .map(stats -> new DailyReportResponse(
                        stats.getMerchantId(),
                        stats.getDay(),
                        stats.getPaymentsCount(),
                        stats.getCompletedAmountMinor(),
                        stats.getRefundedAmountMinor()
                ))
                .orElseGet(() -> new DailyReportResponse(
                        merchantId,
                        date,
                        0L,
                        0L,
                        0L
                ));
    }
}
