-- V11__index_tab_entry_entry_date.sql
-- Tab entries are now fetched ordered by entry_date (keyset-paginated with created_at as the
-- tiebreaker). This index mirrors the existing (group_id, created_at DESC) index so the new
-- ORDER BY / keyset predicate is index-backed.

SET search_path = group_service;

CREATE INDEX idx_tab_entry_group_id_entry_date
    ON tab_entries (group_id, entry_date DESC, created_at DESC);
