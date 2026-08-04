-- V2__add_inactivity_retention.sql
-- Supports the inactivity-based account-retention sweep: an idempotency guard so the warning email
-- is not re-sent every day of the grace period, plus the indexes the sweep's range scans need.

ALTER TABLE user_service.users_registered
    ADD COLUMN deletion_warning_sent_at TIMESTAMPTZ;

-- last_signed_in_at has been written on every sign-in since V1 but never read until now, so neither
-- table had an index on it. Both retention passes scan it.
CREATE INDEX idx_users_registered_last_signed_in_at
    ON user_service.users_registered (last_signed_in_at);

CREATE INDEX idx_users_anonymous_last_signed_in_at
    ON user_service.users_anonymous (last_signed_in_at);
