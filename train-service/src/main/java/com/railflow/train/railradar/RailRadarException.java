package com.railflow.train.railradar;

import com.railflow.common.web.ApiException;
import org.springframework.http.HttpStatus;

/**
 * An answer from RailRadar that retrying cannot change (unknown train, bad date, ...). It is ignored by the circuit
 * breaker: a client error says nothing about the upstream's health.
 */
public class RailRadarException extends ApiException {

    public RailRadarException(HttpStatus status, String code, String message) {
        super(status, code, message);
    }

    /** Upstream codes we pass through; anything else becomes a generic 502. */
    static RailRadarException fromUpstream(int status, String code, String message) {
        String safeCode = code == null ? "UPSTREAM_ERROR" : code.replace(':', '_');
        String msg = message == null || message.isBlank() ? "RailRadar rejected the request" : message;
        if ("PLAN_UPGRADE_REQUIRED".equals(code)) {
            return new RailRadarException(HttpStatus.NOT_IMPLEMENTED, "RAILRADAR_PLAN_UPGRADE_REQUIRED",
                    "This live data (IRCTC seats, fares, PNR) needs a paid RailRadar plan; it is not enabled here");
        }
        return switch (status) {
            case 400, 422 -> new RailRadarException(HttpStatus.BAD_REQUEST, "RAILRADAR_" + safeCode, msg);
            case 404 -> new RailRadarException(HttpStatus.NOT_FOUND, "RAILRADAR_" + safeCode, msg);
            case 403 -> new RailRadarException(HttpStatus.BAD_GATEWAY, "RAILRADAR_" + safeCode, msg);
            default -> new RailRadarException(HttpStatus.BAD_GATEWAY, "RAILRADAR_UPSTREAM_ERROR", msg);
        };
    }
}
