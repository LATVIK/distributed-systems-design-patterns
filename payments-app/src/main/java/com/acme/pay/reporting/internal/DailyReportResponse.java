package com.acme.pay.reporting.internal;

import com.acme.pay.reporting.DailyReportView;

import java.time.LocalDate;

public record DailyReportResponse(
        String merchantId,
        LocalDate date,
        long paymentsCount,
        long completedAmountMinor,
        long refundedAmountMinor
) {

    public static DailyReportResponse from(DailyReportView view) {
        return new DailyReportResponse(
                view.merchantId(),
                view.date(),
                view.paymentsCount(),
                view.completedAmountMinor(),
                view.refundedAmountMinor()
        );
    }
}
