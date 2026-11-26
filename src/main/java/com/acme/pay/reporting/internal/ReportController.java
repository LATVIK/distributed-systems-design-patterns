package com.acme.pay.reporting.internal;

import com.acme.pay.reporting.DailyReportView;
import com.acme.pay.reporting.ReportingApi;
import com.acme.pay.shared.MerchantId;
import jakarta.validation.constraints.NotBlank;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.ZoneOffset;

@Validated
@RestController
@RequestMapping("/api/reports")
public class ReportController {

    private final ReportingApi reportingApi;

    public ReportController(ReportingApi reportingApi) {
        this.reportingApi = reportingApi;
    }

    @GetMapping("/daily")
    public DailyReportResponse getDailyReport(
            @RequestParam @NotBlank(message = "merchantId must not be blank") String merchantId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date
    ) {
        LocalDate effectiveDate = date != null ? date : LocalDate.now(ZoneOffset.UTC);
        DailyReportView view = reportingApi.dailyReport(MerchantId.of(merchantId), effectiveDate);
        return DailyReportResponse.from(view);
    }
}
