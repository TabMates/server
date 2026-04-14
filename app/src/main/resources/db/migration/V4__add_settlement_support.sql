-- V4__add_settlement_support.sql
-- Widens entry_type to VARCHAR(12) to accommodate "SETTLEMENT" (10 chars,
-- but extra headroom avoids future exact-fit issues).
-- Adds a nullable received_by_user_id column for SETTLEMENT entries.
-- NULL for EXPENSE and INCOME entries.

SET search_path = group_service;

-- Widen entry_type on the main table
ALTER TABLE tab_entries
    ALTER COLUMN entry_type TYPE VARCHAR(12);

-- Widen entry_type on the history table
ALTER TABLE tab_entry_history
    ALTER COLUMN entry_type TYPE VARCHAR(12);

-- Nullable column for the money recipient in SETTLEMENT entries.
-- References the global participants table; ON DELETE SET NULL so that
-- deleting a user record does not cascade-delete settlement history.
ALTER TABLE tab_entries
    ADD COLUMN received_by_user_id UUID NULL
        REFERENCES group_service.group_participants (user_id) ON DELETE SET NULL;

-- History table: plain nullable column only (no FK — history is immutable audit data).
ALTER TABLE tab_entry_history
    ADD COLUMN received_by_user_id UUID NULL;

