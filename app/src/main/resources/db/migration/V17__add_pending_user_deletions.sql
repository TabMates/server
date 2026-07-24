-- V17__add_pending_user_deletions.sql
-- Durability marker for the account-deletion cascade. A row is written in the same transaction that
-- deletes the user row, then cleared once UserEvent.Deleted has been published AND confirmed by the
-- broker. If the broker is unreachable at delete time the row survives, and a periodic sweep
-- (PendingUserDeletionSweeper) re-publishes it — so cross-module PII cleanup (group participation,
-- device tokens) can never be silently orphaned by a lost publish.

SET search_path = user_service;

CREATE TABLE pending_user_deletions (
    user_id    UUID         NOT NULL PRIMARY KEY,
    username   VARCHAR(255) NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- Drives the sweep: scan markers older than the grace period that were never confirmed.
CREATE INDEX idx_pending_user_deletions_created_at ON pending_user_deletions (created_at);
