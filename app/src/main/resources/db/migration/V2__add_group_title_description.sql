-- V2__add_group_title_description.sql
-- Adds title (NOT NULL, default 'Untitled') and description (nullable) to groups.

SET search_path = group_service;

ALTER TABLE groups
    ADD COLUMN IF NOT EXISTS title       VARCHAR(255)  NOT NULL DEFAULT 'Untitled',
    ADD COLUMN IF NOT EXISTS description VARCHAR(1000)          DEFAULT NULL;

-- Back-fill is handled by the DEFAULT above.
-- Drop the column default so the application is always required to supply the title.
ALTER TABLE groups
    ALTER COLUMN title DROP DEFAULT;

