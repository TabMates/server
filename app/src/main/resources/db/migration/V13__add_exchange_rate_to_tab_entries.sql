-- V13__add_exchange_rate_to_tab_entries.sql
-- Adds the exchange rate locked in when a tab entry was created (units of the group's default
-- currency per 1 unit of the entry's currency), so foreign-currency debts stop drifting with
-- live rate updates. Nullable: NULL means "no snapshot" (same-currency entry, rate unavailable
-- at creation, or pre-feature row awaiting backfill) and clients fall back to live conversion.
-- Scale 8 (vs 4 for amounts) because cross rates like JPY->EUR need more fractional digits.
-- Existing rows are deliberately NOT backfilled: they stay NULL and clients keep converting
-- them with live rates; only entries created/edited after this feature lock in a rate.

SET search_path = group_service;

ALTER TABLE tab_entries
    ADD COLUMN exchange_rate NUMERIC(19, 8);
ALTER TABLE tab_entry_history
    ADD COLUMN exchange_rate NUMERIC(19, 8);
