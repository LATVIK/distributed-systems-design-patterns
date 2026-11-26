package com.acme.pay.reporting;

import com.acme.pay.shared.MerchantId;

import java.time.LocalDate;

public interface ReportingApi {

    DailyReportView dailyReport(MerchantId merchantId, LocalDate date);
}
