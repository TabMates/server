-- V5__add_default_currency_to_groups.sql
-- Adds a default_currency column (ISO 4217, VARCHAR(3)) to the groups table.
-- Existing rows default to 'EUR'.

SET search_path = group_service;

ALTER TABLE groups
    ADD COLUMN default_currency VARCHAR(3) NOT NULL DEFAULT 'EUR';

