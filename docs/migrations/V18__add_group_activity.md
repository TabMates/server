# V18 – Group activity log

**Migration file:** `V18__add_group_activity.sql`

## Summary

Adds `group_service.group_activity` and `group_service.group_activity_change`: one append-only,
cursor-paged event log per group, serving `GET /api/activity` and the `ACTIVITY_EVENT` websocket
message.

The server already recorded every tab-entry change in `tab_entry_history` but exposed none of it,
`group_membership_history` was never written to at all, and group renames or currency changes had no
history beyond `groups.updated_at`. The client therefore built its Activity tab from current state,
which collapsed three edits into one row and lost a deleted entry's history entirely.

`group_activity` stores **events**, not state. `tab_entry_history` is unchanged and remains the
per-entry snapshot store; this feature is purely additive.

## Affected tables

### `group_service.group_activity`

| Column            | Type             | Nullable | Notes                                                       |
|-------------------|------------------|----------|-------------------------------------------------------------|
| `id`              | `UUID`           | no       | Primary key                                                  |
| `seq`             | `BIGSERIAL`      | no       | Unique. The client's cursor; ordering is always by this      |
| `group_id`        | `UUID`           | no       | FK → `groups(id)` `ON DELETE CASCADE`                        |
| `occurred_at`     | `TIMESTAMPTZ`    | no       | Display only, never used for ordering                        |
| `actor_user_id`   | `UUID`           | no       | **No FK** — see below                                        |
| `type`            | `VARCHAR(32)`    | no       | `ENTRY_* / MEMBER_* / GROUP_*`                               |
| `tab_entry_id`    | `UUID`           | yes      | Set for `ENTRY_*`. **No FK**                                 |
| `entry_type`      | `VARCHAR(12)`    | yes      | `EXPENSE / INCOME / SETTLEMENT`                              |
| `entry_title`     | `VARCHAR(255)`   | yes      | Snapshot at event time                                       |
| `amount`          | `NUMERIC(19,4)`  | yes      | Snapshot at event time                                       |
| `currency`        | `VARCHAR(3)`     | yes      |                                                              |
| `target_user_id`  | `UUID`           | yes      | Set for `MEMBER_*`. **No FK**                                |
| `target_username` | `VARCHAR(255)`   | yes      | Snapshot, so the row survives the member's removal           |
| `entry_version`   | `INT`            | yes      | The `tab_entries.version` this event produced                |

Index: `idx_group_activity_group_seq (group_id, seq)`. The `UNIQUE` constraint on `seq` already
provides the index the cursor needs, so no separate `(seq)` index is created.

### `group_service.group_activity_change`

| Column        | Type           | Nullable | Notes                                          |
|---------------|----------------|----------|------------------------------------------------|
| `id`          | `UUID`         | no       | Primary key                                     |
| `activity_id` | `UUID`         | no       | FK → `group_activity(id)` `ON DELETE CASCADE`   |
| `field`       | `VARCHAR(32)`  | no       | `TITLE / DESCRIPTION / AMOUNT / …`              |
| `old_value`   | `VARCHAR(512)` | yes      | Both null for `SPLITS`, which is a flag         |
| `new_value`   | `VARCHAR(512)` | yes      | 512 fits a tab entry's 256-char description     |

## Notes

### The user and entry id columns deliberately have no foreign keys

`tab_entry_history.changed_by_user_id` **does** foreign-key `group_participants`, and that single FK
is why `TabEntryHistoryRepository.deleteByGroupId` exists and has to be called by hand from
`GroupService.deleteGroupAndCleanup`: without it, history rows keep the group's participants
un-deletable.

`group_activity` avoids this. `group_id` cascades from `groups`; `actor_user_id`, `target_user_id`
and `tab_entry_id` are plain UUIDs; `target_username` is denormalized so a row still renders once the
participant row is gone. Consequences:

- `deleteGroupAndCleanup` needs **no** new line — verified by the existing group-deletion tests.
- `group_activity` is deliberately **absent** from
  `GroupParticipantRepository.isReferencedByAnyGroupData`. That query guards foreign keys, and this
  table has none.
- `PlaceholderClaimService` gains a `reassignAllUserReferences` call for `group_activity` (and one
  for `group_membership_history`, which *does* have FKs and would otherwise reject the placeholder
  delete outright).
- `GroupParticipantService.anonymizeOrDeleteParticipant` overwrites `target_username` on account
  deletion. An append-only log that denormalizes a username would otherwise be the one place a real
  name survived an erasure request.

### `seq` ordering

`BIGSERIAL` assigns values at `INSERT`, not at `COMMIT`, so two concurrent writers can take seq 5 and
6 and commit in the opposite order — a client polling in between would store 6 as its cursor and
never be able to ask for 5 again. `GroupActivityService` therefore takes a global
`pg_advisory_xact_lock` immediately before the insert, which makes seq order and commit order the
same thing for the rest of the transaction.

`seq` is monotonic but **not gapless**: a rolled-back transaction burns a value. This is harmless for
a `seq > since` cursor.

### Backfill

The migration inserts, in one statement ordered by `occurred_at`:

- one row per existing `tab_entry_history` row (`CREATED`/`UPDATED`/`DELETED` →
  `ENTRY_CREATED`/`ENTRY_UPDATED`/`ENTRY_DELETED`), and
- one `GROUP_CREATED` row per group from `groups.created_at` / `groups.creator_id`.

The single sorted statement is load-bearing: it is what makes the generated `seq` chronological
across both sources and puts each group's `GROUP_CREATED` before that group's own entries, even when
one group was created after another group's entries already existed. This cannot be corrected later
without renumbering every client's cursor.

Historical `ENTRY_UPDATED` diffs are reconstructed with a `LAG(...) OVER (PARTITION BY tab_entry_id
ORDER BY version)` window and are best-effort: a field whose previous value cannot be determined
produces no change row rather than a wrong one. Historical `SPLITS` flags are not reconstructed from
`splits_snapshot`.

`group_membership_history` is empty (nothing ever wrote to it), so historical joins and leaves are
simply absent rather than synthesized.

### Verification performed

Against a seeded pre-V18 database:

- `SELECT count(*) FROM (SELECT occurred_at, LAG(occurred_at) OVER (ORDER BY seq) prev FROM group_activity) t WHERE prev > occurred_at` → `0`
- `ENTRY_*` row count equals `tab_entry_history` row count; `GROUP_CREATED` count equals the group count
- every group's `GROUP_CREATED` holds the lowest `seq` for that group
- `DELETE FROM groups WHERE id = …` removed the group's `group_activity` and `group_activity_change`
  rows and raised no FK error
- a participant referenced only by `group_activity` deleted cleanly, and the row still rendered via
  `target_username`
- Hibernate `ddl-auto: validate` accepts this DDL, and `ddl-auto: update` (the dev profile, where
  Flyway is disabled) produces an equivalent schema
