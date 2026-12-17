package com.acme.pay.reporting.internal;

import com.acme.pay.payments.PaymentCompleted;
import com.acme.pay.payments.PaymentRefunded;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

@Component
public class StatsProjector {

    private final ReportService reportService;

    public StatsProjector(ReportService reportService) {
        this.reportService = reportService;
    }

    @ApplicationModuleListener
    public void on(PaymentCompleted event) {
        reportService.recordPaymentCompleted(
                event.merchantId(),
                event.amount(),
                event.completedAt()
        );
    }

    @ApplicationModuleListener
    public void on(PaymentRefunded event) {
        reportService.recordPaymentRefunded(
                event.merchantId(),
                event.amount(),
                event.refundedAt()
        );
    }
}
