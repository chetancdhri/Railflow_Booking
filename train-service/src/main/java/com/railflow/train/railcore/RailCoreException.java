package com.railflow.train.railcore;

import com.railflow.common.web.ApiException;
import org.springframework.http.HttpStatus;

/**
 * An answer from RailCore that retrying cannot change (unknown train, bad date, endpoint outside the plan). It is
 * ignored by the circuit breaker: a client error says nothing about the upstream's health.
 */
public class RailCoreException extends ApiException {

    public static final String PLAN_REQUIRED = "RAILCORE_PLAN_UPGRADE_REQUIRED";

    public RailCoreException(HttpStatus status, String code, String message) {
        super(status, code, message);
    }

    static RailCoreException planRequired() {
        return new RailCoreException(HttpStatus.NOT_IMPLEMENTED, PLAN_REQUIRED,
                "This data needs a higher RailCore plan than the one configured here");
    }

    /** Upstream codes we pass through; anything else becomes a generic 502. */
    static RailCoreException fromUpstream(int status, String code, String message) {
        if ("PLAN_ENDPOINT_DISABLED".equals(code) || "SCOPE_MISSING".equals(code)) {
            return planRequired();
        }
        String safeCode = code == null ? "UPSTREAM_ERROR" : code.replaceAll("[^A-Z0-9_]", "_");
        String msg = message == null || message.isBlank() ? "RailCore rejected the request" : message;
        return switch (status) {
            case 400, 422 -> new RailCoreException(HttpStatus.BAD_REQUEST, "RAILCORE_" + safeCode, msg);
            case 404 -> new RailCoreException(HttpStatus.NOT_FOUND, "RAILCORE_" + safeCode, msg);
            default -> new RailCoreException(HttpStatus.BAD_GATEWAY, "RAILCORE_UPSTREAM_ERROR", msg);
        };
    }
}
