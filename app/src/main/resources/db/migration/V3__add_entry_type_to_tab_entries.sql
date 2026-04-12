-- Add entry_type column to tab_entries.
-- EXPENSE is the default for all existing rows (backward-compatible).
ALTER TABLE group_service.tab_entries
    ADD COLUMN entry_type VARCHAR(10) NOT NULL DEFAULT 'EXPENSE';

-- Add entry_type column to tab_entry_history.
-- All historical snapshots are back-filled as EXPENSE.
ALTER TABLE group_service.tab_entry_history
    ADD COLUMN entry_type VARCHAR(10) NOT NULL DEFAULT 'EXPENSE';

