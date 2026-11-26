package com.acme.pay.controller;

import com.acme.pay.entity.DailyMerchantStatsEntity;

import java.time.LocalDate;

public record DailyReportResponse(
        String merchantId,
        LocalDate date,
        long paymentsCount,
        long completedAmountMinor,
        long refundedAmountMinor
) {

    public static DailyReportResponse from(DailyMerchantStatsEntity entity) {
        return new DailyReportResponse(
                entity.getMerchantId(),
                entity.getDay(),
                entity.getPaymentsCount(),
                entity.getCompletedAmountMinor(),
                entity.getRefundedAmountMinor()
        );
    }
}
