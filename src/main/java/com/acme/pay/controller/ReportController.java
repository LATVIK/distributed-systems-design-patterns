package com.acme.pay.controller;

import com.acme.pay.entity.DailyMerchantStatsEntity;
import com.acme.pay.service.ReportService;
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

    private final ReportService reportService;

    public ReportController(ReportService reportService) {
        this.reportService = reportService;
    }

    @GetMapping("/daily")
    public DailyReportResponse getDailyReport(
            @RequestParam @NotBlank(message = "merchantId must not be blank") String merchantId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date
    ) {
        LocalDate effectiveDate = date != null ? date : LocalDate.now(ZoneOffset.UTC);
        DailyMerchantStatsEntity stats = reportService.getDailyReport(merchantId, effectiveDate);
        return DailyReportResponse.from(stats);
    }
}
