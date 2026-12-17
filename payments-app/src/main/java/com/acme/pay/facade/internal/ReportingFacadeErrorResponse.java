package com.acme.pay.facade.internal;

import java.time.Instant;

public record ReportingFacadeErrorResponse(
        int status,
        String error,
        String code,
        String message,
        Instant timestamp
) {

    public static ReportingFacadeErrorResponse reportingUnavailable(String message) {
        return new ReportingFacadeErrorResponse(
                503,
                "Service Unavailable",
                "REPORTING_UNAVAILABLE",
                message,
                Instant.now()
        );
    }
}
