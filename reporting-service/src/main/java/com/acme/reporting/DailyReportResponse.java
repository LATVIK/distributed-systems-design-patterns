package com.acme.reporting;

import java.time.LocalDate;

public record DailyReportResponse(
        String merchantId,
        LocalDate date,
        long paymentsCount,
        long completedAmountMinor,
        long refundedAmountMinor
) {
}
