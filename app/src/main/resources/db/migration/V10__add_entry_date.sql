-- V10__add_entry_date.sql
-- Adds entry_date: the calendar date on which the tab entry (expense/income/settlement)
-- actually happened, as opposed to created_at (when the record was created on the server).
-- Existing rows are backfilled from the creation timestamp before NOT NULL is enforced.

SET search_path = group_service;

ALTER TABLE tab_entries
    ADD COLUMN entry_date DATE;
UPDATE tab_entries
    SET entry_date = (created_at AT TIME ZONE 'UTC')::date
    WHERE entry_date IS NULL;
ALTER TABLE tab_entries
    ALTER COLUMN entry_date SET NOT NULL;

ALTER TABLE tab_entry_history
    ADD COLUMN entry_date DATE;
UPDATE tab_entry_history
    SET entry_date = (original_created_at AT TIME ZONE 'UTC')::date
    WHERE entry_date IS NULL;
ALTER TABLE tab_entry_history
    ALTER COLUMN entry_date SET NOT NULL;
