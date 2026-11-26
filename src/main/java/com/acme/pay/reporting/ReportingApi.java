package com.acme.pay.reporting;

import com.acme.pay.shared.MerchantId;
import com.acme.pay.shared.Money;

import java.time.Instant;
import java.time.LocalDate;

public interface ReportingApi {

    DailyReportView dailyReport(MerchantId merchantId, LocalDate date);

    /**
     * Transitional synchronous projection method for Step B4.
     * Replaced by @ApplicationModuleListener on PaymentCompleted in Step B5.
     */
    void recordPaymentCompleted(MerchantId merchantId, Money amount, Instant completedAt);

    /**
     * Transitional synchronous projection method for Step B4.
     * Replaced by @ApplicationModuleListener on PaymentRefunded in Step B5.
     */
    void recordPaymentRefunded(MerchantId merchantId, Money amount, Instant refundedAt);
}
