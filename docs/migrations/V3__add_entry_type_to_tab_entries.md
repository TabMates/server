# V3 – Add `entry_type` to `tab_entries` and `tab_entry_history`

**Migration file:** `V3__add_entry_type_to_tab_entries.sql`

## Summary

Adds a `VARCHAR(10) NOT NULL DEFAULT 'EXPENSE'` column `entry_type` to both
`group_service.tab_entries` and `group_service.tab_entry_history`.

This enables each `TabEntry` to be classified as either an **expense** (money
flows out of the group; the classic split-bill use case) or an **income** (money
flows into the group, e.g. a refund or reimbursement that should be redistributed
among participants).

## Schema Changes

| Table | Column | Type | Nullable | Default |
|---|---|---|---|---|
| `group_service.tab_entries` | `entry_type` | `VARCHAR(10)` | NO | `'EXPENSE'` |
| `group_service.tab_entry_history` | `entry_type` | `VARCHAR(10)` | NO | `'EXPENSE'` |

## Backward Compatibility

All existing rows are back-filled with `'EXPENSE'`, preserving the original
semantics for pre-existing data. The change is fully additive and non-destructive.

## Application Changes

- New domain enum `EntryType` (`EXPENSE` | `INCOME`) in
  `tabgroup/domain/model/TabEntry.kt`.
- New DB enum `EntryTypeDatabase` in
  `tabgroup/infra/database/entities/types/EntryTypeDatabase.kt`.
- `entryType` field added to `TabEntryEntity`, `TabEntryHistoryEntity`,
  `TabEntry` (domain), `TabEntryDto`, and `NewTabEntryDto`.
- `TabEntryService.addTabEntry` and `updateTabEntry` accept the optional
  `entryType` parameter (defaults to `EXPENSE`).
- WebSocket clients send `entryType` in `NewTabEntryDto`; the server broadcasts
  it back in `TabEntryDto`.

## Semantics

| `entryType` | `paidBy` meaning | `splits` meaning |
|---|---|---|
| `EXPENSE` | Who paid the bill out of pocket | What each participant owes |
| `INCOME` | Who collected/received the money on behalf of the group | How the incoming amount is redistributed to each participant |

