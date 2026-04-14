# V4 — Add Settlement Support

## Summary

Introduces the `SETTLEMENT` entry type so participants can record direct
money-transfer settlements alongside regular expenses and incomes.

## Schema Changes

### `group_service.tab_entries`

| Column | Change |
|---|---|
| `entry_type` | widened from `VARCHAR(10)` → `VARCHAR(12)` |
| `received_by_user_id` | new nullable `UUID`, FK → `group_participants(user_id)` `ON DELETE SET NULL` |

### `group_service.tab_entry_history`

| Column | Change |
|---|---|
| `entry_type` | widened from `VARCHAR(10)` → `VARCHAR(12)` |
| `received_by_user_id` | new nullable `UUID`, no FK (history is immutable audit data) |

## Semantics

- `received_by_user_id` is **non-null only for `SETTLEMENT` entries**.
- `EXPENSE` and `INCOME` entries always have `received_by_user_id = NULL`.
- Settlements always have an empty splits list.
- Balance calculation remains entirely on the client.

## Backwards Compatibility

All existing rows receive `received_by_user_id = NULL` automatically (column default).
The `entry_type` widening is non-destructive.

