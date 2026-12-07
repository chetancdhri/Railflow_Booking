package com.railflow.auth.audit;

import jakarta.servlet.http.HttpServletRequest;

/** Who is on the other end of a request, for the audit trail. */
public record ClientInfo(String ip, String userAgent) {

    public static final ClientInfo UNKNOWN = new ClientInfo(null, null);

    /**
     * Each proxy appends the address it saw to X-Forwarded-For, so a client can forge the left-most entries but
     * not the ones our own proxies append. Take the entry {@code trustedHops} from the right.
     */
    public static ClientInfo from(HttpServletRequest req, int trustedHops) {
        String ip = req.getRemoteAddr();
        String xff = req.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            String[] hops = xff.split(",");
            int idx = Math.max(0, hops.length - trustedHops);
            ip = hops[idx].trim();
        }
        String ua = req.getHeader("User-Agent");
        return new ClientInfo(truncate(ip, 64), truncate(ua, 256));
    }

    private static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
