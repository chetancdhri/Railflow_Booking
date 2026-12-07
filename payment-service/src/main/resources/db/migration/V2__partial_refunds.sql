-- Multiple partial refunds per payment (waitlist drop at charting, then cancellation)
ALTER TABLE payments ADD COLUMN last_refund_amount NUMERIC(12, 2);
ALTER TABLE payments ADD COLUMN refund_count INT NOT NULL DEFAULT 0;
