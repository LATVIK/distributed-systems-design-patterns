package com.acme.pay.facade.internal;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Strangler Fig facade keeping external GET /api/reports/** endpoints on :8080 while delegating to reporting-service.
 */
@RestController
@RequestMapping("/api/reports")
public class ReportingFacadeController {

    private final ReportingFacadeClient client;

    ReportingFacadeController(ReportingFacadeClient client) {
        this.client = client;
    }

    @GetMapping("/**")
    public ResponseEntity<?> proxyGet(HttpServletRequest request) {
        return client.forwardGet(request.getRequestURI(), request.getQueryString());
    }
}
