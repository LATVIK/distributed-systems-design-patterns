package com.acme.pay.facade.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.URI;
import java.time.Duration;

/**
 * Strangler Fig HTTP proxy client forwarding reporting requests from payments-app to reporting-service.
 */
@Component
class ReportingFacadeClient {

    private static final Logger log = LoggerFactory.getLogger(ReportingFacadeClient.class);

    private final RestClient restClient;
    private final String baseUrl;

    @Autowired
    ReportingFacadeClient(
            RestClient.Builder restClientBuilder,
            @Value("${reporting.base-url:http://localhost:8081}") String baseUrl,
            @Value("${reporting.connect-timeout:2s}") Duration connectTimeout,
            @Value("${reporting.read-timeout:5s}") Duration readTimeout
    ) {
        this(buildRestClient(restClientBuilder, connectTimeout, readTimeout), baseUrl);
    }

    ReportingFacadeClient(RestClient restClient, String baseUrl) {
        this.restClient = restClient;
        this.baseUrl = normalizeBaseUrl(baseUrl);
    }

    ResponseEntity<?> forwardGet(String requestPath, String queryString) {
        URI targetUri = buildTargetUri(requestPath, queryString);
        try {
            return restClient.get()
                    .uri(targetUri)
                    .exchange((req, res) -> {
                        HttpStatusCode status = res.getStatusCode();
                        if (status.is5xxServerError()) {
                            log.warn("reporting-service returned HTTP {} for {}", status.value(), targetUri);
                            return serviceUnavailable();
                        }
                        byte[] body = res.getBody().readAllBytes();
                        MediaType contentType = res.getHeaders().getContentType();
                        ResponseEntity.BodyBuilder builder = ResponseEntity.status(status);
                        if (contentType != null) {
                            builder.contentType(contentType);
                        } else if (body.length > 0) {
                            builder.contentType(MediaType.APPLICATION_JSON);
                        }
                        return body.length > 0 ? builder.body(body) : builder.build();
                    });
        } catch (RestClientException ex) {
            log.warn("reporting-service unavailable for {}: {}", targetUri, ex.getMessage());
            return serviceUnavailable();
        }
    }

    private URI buildTargetUri(String requestPath, String queryString) {
        String rawPath = requestPath != null ? requestPath : "";
        if (!rawPath.startsWith("/api/reports")) {
            throw new IllegalArgumentException("Unsupported reporting path");
        }
        StringBuilder target = new StringBuilder(baseUrl).append(rawPath);
        if (queryString != null && !queryString.isEmpty()) {
            target.append('?').append(queryString);
        }
        URI resolved = URI.create(target.toString()).normalize();
        URI base = URI.create(baseUrl);
        if (!java.util.Objects.equals(base.getAuthority(), resolved.getAuthority())
                || resolved.getPath() == null
                || !resolved.getPath().startsWith("/api/reports")) {
            throw new IllegalArgumentException("Invalid reporting path");
        }
        return resolved;
    }

    private static ResponseEntity<ReportingFacadeErrorResponse> serviceUnavailable() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .contentType(MediaType.APPLICATION_JSON)
                .body(ReportingFacadeErrorResponse.reportingUnavailable(
                        "Reporting service is currently unavailable"
                ));
    }

    private static RestClient buildRestClient(
            RestClient.Builder builder,
            Duration connectTimeout,
            Duration readTimeout
    ) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(connectTimeout);
        requestFactory.setReadTimeout(readTimeout);
        return builder.requestFactory(requestFactory).build();
    }

    private static String normalizeBaseUrl(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return "http://localhost:8081";
        }
        String trimmed = baseUrl.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }
}
