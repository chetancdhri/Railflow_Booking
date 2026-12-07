package com.railflow.analytics.service;

import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class AnalyticsQueries {

    private final JdbcTemplate jdbc;

    public Map<String, Object> summary(int days) {
        Map<String, Object> m = jdbc.queryForMap("""
                SELECT count(*)                                                        AS total_bookings,
                       count(*) FILTER (WHERE confirmed_at IS NOT NULL)                AS confirmed,
                       count(*) FILTER (WHERE status = 'CANCELLED')                    AS cancelled,
                       count(*) FILTER (WHERE status = 'EXPIRED')                      AS expired,
                       count(*) FILTER (WHERE status = 'FAILED')                       AS failed,
                       COALESCE(sum(seats) FILTER (WHERE confirmed_at IS NOT NULL), 0) AS seats_sold,
                       COALESCE(sum(amount) FILTER (WHERE confirmed_at IS NOT NULL), 0) AS gross_revenue,
                       COALESCE(sum(refund_amount), 0)                                 AS refunds,
                       COALESCE(avg(amount) FILTER (WHERE confirmed_at IS NOT NULL), 0) AS avg_ticket_value
                FROM booking_facts WHERE created_at >= now() - make_interval(days => ?)
                """, days);
        long total = ((Number) m.get("total_bookings")).longValue();
        long confirmed = ((Number) m.get("confirmed")).longValue();
        m.put("conversion_rate", total == 0 ? 0 : Math.round(confirmed * 1000.0 / total) / 10.0);
        m.put("net_revenue", ((java.math.BigDecimal) m.get("gross_revenue")).subtract((java.math.BigDecimal) m.get("refunds")));
        Map<String, Object> pay = jdbc.queryForMap("""
                SELECT COALESCE(sum(events) FILTER (WHERE event_type = 'PAYMENT_SUCCEEDED'), 0) AS ok,
                       COALESCE(sum(events) FILTER (WHERE event_type = 'PAYMENT_FAILED'), 0)    AS ko
                FROM payment_daily WHERE day >= current_date - ?
                """, days);
        long ok = ((Number) pay.get("ok")).longValue();
        long ko = ((Number) pay.get("ko")).longValue();
        m.put("payment_success_rate", ok + ko == 0 ? 0 : Math.round(ok * 1000.0 / (ok + ko)) / 10.0);
        return m;
    }

    public List<Map<String, Object>> daily(int days) {
        return jdbc.queryForList("""
                SELECT d::date AS day,
                       count(f.booking_id)                                                AS bookings,
                       count(f.booking_id) FILTER (WHERE f.confirmed_at IS NOT NULL)       AS confirmed,
                       COALESCE(sum(f.amount) FILTER (WHERE f.confirmed_at IS NOT NULL), 0) AS revenue,
                       COALESCE(sum(f.refund_amount), 0)                                  AS refunds
                FROM generate_series(current_date - (? - 1), current_date, INTERVAL '1 day') d
                LEFT JOIN booking_facts f ON f.created_at::date = d::date
                GROUP BY d ORDER BY d
                """, days);
    }

    public List<Map<String, Object>> topRoutes(int days, int limit) {
        return jdbc.queryForList("""
                SELECT from_station, to_station, count(*) AS bookings, sum(seats) AS seats,
                       COALESCE(sum(amount), 0) AS revenue
                FROM booking_facts WHERE confirmed_at IS NOT NULL AND created_at >= now() - make_interval(days => ?)
                GROUP BY from_station, to_station ORDER BY revenue DESC LIMIT ?
                """, days, limit);
    }

    public List<Map<String, Object>> trains(int days) {
        return jdbc.queryForList("""
                SELECT train_number, train_name, count(*) AS bookings, sum(seats) AS seats,
                       COALESCE(sum(amount), 0) AS revenue,
                       count(*) FILTER (WHERE status = 'CANCELLED') AS cancellations
                FROM booking_facts WHERE confirmed_at IS NOT NULL AND created_at >= now() - make_interval(days => ?)
                GROUP BY train_number, train_name ORDER BY revenue DESC
                """, days);
    }

    public List<Map<String, Object>> classMix(int days) {
        return jdbc.queryForList("""
                SELECT coach_type, sum(seats) AS seats, COALESCE(sum(amount), 0) AS revenue
                FROM booking_facts WHERE confirmed_at IS NOT NULL AND created_at >= now() - make_interval(days => ?)
                GROUP BY coach_type ORDER BY revenue DESC
                """, days);
    }
}
