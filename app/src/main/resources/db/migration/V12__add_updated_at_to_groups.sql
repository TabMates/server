-- V12__add_updated_at_to_groups.sql
-- Adds updated_at to groups so the account-wide delta sync (GET /api/sync?since=) can detect
-- both metadata edits and membership changes on a group. Existing rows are backfilled from
-- created_at before NOT NULL is enforced.

SET search_path = group_service;

ALTER TABLE groups
    ADD COLUMN updated_at TIMESTAMPTZ;
UPDATE groups
    SET updated_at = created_at
    WHERE updated_at IS NULL;
ALTER TABLE groups
    ALTER COLUMN updated_at SET NOT NULL;

-- Supports the delta query: groups belonging to a user changed since a cursor.
CREATE INDEX idx_groups_updated_at ON groups (updated_at);
