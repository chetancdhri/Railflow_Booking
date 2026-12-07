-- Brute-force lockout
ALTER TABLE users ADD COLUMN failed_attempts INT NOT NULL DEFAULT 0;
ALTER TABLE users ADD COLUMN locked_until TIMESTAMPTZ;

-- Append-only security audit trail
CREATE TABLE auth_audit (
    id         BIGSERIAL PRIMARY KEY,
    created_at TIMESTAMPTZ  NOT NULL,
    event      VARCHAR(40)  NOT NULL,
    user_id    UUID,
    email      VARCHAR(254),
    ip         VARCHAR(64),
    user_agent VARCHAR(256),
    detail     VARCHAR(500)
);
CREATE INDEX idx_auth_audit_user ON auth_audit (user_id, id DESC);
CREATE INDEX idx_auth_audit_event ON auth_audit (event, id DESC);

-- The audit log is append-only for the application role: history cannot be rewritten through the app.
CREATE OR REPLACE FUNCTION auth_audit_immutable() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'auth_audit is append-only';
END;
$$ LANGUAGE plpgsql;
CREATE TRIGGER trg_auth_audit_immutable BEFORE UPDATE OR DELETE ON auth_audit
    FOR EACH ROW EXECUTE FUNCTION auth_audit_immutable();
