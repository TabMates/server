ALTER TABLE group_service.tab_entries
    ALTER COLUMN description TYPE VARCHAR(256)
    USING convert_from(lo_get(description), 'UTF8');

ALTER TABLE group_service.tab_entry_history
    ALTER COLUMN description TYPE VARCHAR(256)
    USING convert_from(lo_get(description), 'UTF8');

ALTER TABLE group_service.tab_entry_history
    ALTER COLUMN splits_snapshot TYPE VARCHAR(4096)
    USING convert_from(lo_get(splits_snapshot), 'UTF8');
