# V13 – Add `exchange_rate` to tab entries

**Migration file:** `V13__add_exchange_rate_to_tab_entries.sql`

## Summary

Adds a nullable `exchange_rate` column to `group_service.tab_entries` and `group_service.tab_entry_history`.

The value is the exchange rate locked in when an entry was created (or its currency last changed):
units of the group's default currency per 1 unit of the entry's currency
(`converted amount = amount × exchange_rate`). Clients capture the rate they display at save time
and send it with the create/update payload; the server stores it verbatim. `NULL` means "no
snapshot" — the entry is in the group's own currency, no rate was available at creation, or the
row predates the feature — and clients fall back to live conversion as before.

This stops foreign-currency debts from drifting with daily rate updates and keeps settled
amounts settled.

## Affected columns

| Table                             | Column          | Type            | Nullable | Default |
|-----------------------------------|-----------------|-----------------|----------|---------|
| `group_service.tab_entries`       | `exchange_rate` | `NUMERIC(19,8)` | yes      | `NULL`  |
| `group_service.tab_entry_history` | `exchange_rate` | `NUMERIC(19,8)` | yes      | `NULL`  |

Scale 8 (vs 4 for `amount`) because cross rates such as JPY→EUR (~0.0067) need more fractional digits.

## Notes

- `TabEntryEntity` and `TabEntryHistoryEntity` gained matching `exchangeRate: BigDecimal?` fields.
- `TabEntryRepository.insertWithId` (native INSERT) now includes the column.
- Existing rows are deliberately not backfilled: they stay `NULL` and clients keep converting
  them with live rates. Only entries created or edited after this feature lock in a rate.
- No index: the column is never used as a query filter.
