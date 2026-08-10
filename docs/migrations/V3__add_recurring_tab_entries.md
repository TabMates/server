# V3__add_recurring_tab_entries.sql

Backs recurring entries: a stored template plus a repetition rule that a sweeper running every couple of hours turns into
ordinary `tab_entries` rows. All three entry types can recur — `EXPENSE`, `INCOME` and `SETTLEMENT`.

## What changed

Four new tables in `group_service`:

- `recurring_series` — the stable identity of a repetition
- `recurring_rules` — an append-only chain of template revisions, `UNIQUE (series_id, sequence_no)`
- `recurring_template_splits` — mirrors `tab_entry_splits`, copied verbatim into each occurrence
- `recurring_exceptions` — a single skipped future date, `UNIQUE (series_id, occurrence_date)`

Plus, on existing tables:

- `tab_entries.recurring_series_id` (FK, `ON DELETE CASCADE`) and `tab_entries.recurring_occurrence_date`,
  a `CHECK` that they are set or null together, and `uq_tab_entries_recurring_series_occurrence`
- `tab_entry_history.recurring_series_id` and `.recurring_occurrence_date` (no FK, no index)

## Why a series and a rule chain, not one mutable row

Editing a recurring entry "from next month onwards" has to leave the schedule's identity intact:
occurrences already written keep their link, a date skipped last week still applies, and the resume
cursor must not reset. If the template were a single mutable row, an edit would either destroy the
previous template outright or need a history table of its own.

The chain gets it for free. An edit closes the current rule (`until_date = effective_from - 1 day`)
and inserts `sequence_no + 1` under the same `series_id`. Materialization always reads just the
latest rule (`ORDER BY start_date DESC LIMIT 1`) — no window function, no CTE, and superseded rows
become frozen history rather than something to reconcile.

The deliberate consequence: un-materialized backlog sitting on a rule that is then superseded is
abandoned, not replayed. Replaying it would apply a stale template days after the user replaced it,
and would let one ancient rule starve the current one indefinitely.

## Why the unique index is the load-bearing constraint

Two writers can produce the same occurrence. The sweeper materializes it on schedule; separately, a
client that rendered the occurrence as an offline placeholder ("ghost") and let the user edit it will
promote it to a real write on reconnect. Both must land on **one** row.

`uq_tab_entries_recurring_series_occurrence` is what guarantees that, rather than any agreement about
how to derive an id. A client sends only slot coordinates — `recurring_series_id` plus
`recurring_occurrence_date` — and the server resolves them: slot taken, return the existing row; slot
free, insert and claim it. A scheme where both sides independently computed a deterministic UUID was
rejected precisely because a client-side bug in that formula produces two different ids, both of
which insert cleanly, with no error anywhere and a duplicate entry in the group.

It is **not** filtered by `deleted_at`, which is the point: a soft-deleted occurrence keeps its slot
claimed forever. Without that, deleting one month's rent would simply resurrect it on the next sweep.

## Why `recurring_occurrence_date` is separate from `entry_date`

A materialized occurrence is an ordinary entry — the user can edit its date like any other. That edit
must not reopen the slot for regeneration, so the uniqueness guarantee binds to the immutable slot
coordinate, not the editable one.

## Why `needs_attention` exists

`GroupParticipant` references on a rule can go stale: leaving or being removed from a group never
deletes data, so a rule's `paid_by_user_id` can point at someone no longer a member. Materializing
that would violate the same current-member invariant `TabEntryService` enforces on every hand-created
entry.

So the sweeper re-checks membership and, on a miss, sets `needs_attention` and writes nothing. It
means exactly one thing — *the template is broken, a human must fix it* — and is cleared by a
successful "this and future" edit. Hitting the per-run occurrence cap does **not** set it: the
`materialized_slot_count` cursor alone is enough for the next sweep to continue.

## Why `materialized_slot_count` is an index, not a date

A skipped occurrence still consumes one of a `COUNT = 12` rule's twelve. Counting slots rather than
written rows makes that, and resuming mid-way through a capped run, plain integer arithmetic.

## Verifying

Dev does not run Flyway (`application-dev.yml` keeps it off with `ddl-auto: update`), so the compose
stack is what exercises this file:

```bash
docker compose -f docker-compose.yml -f docker-compose.build.yml down -v
docker compose -f docker-compose.yml -f docker-compose.build.yml up --build
```

`down -v` forces a genuinely empty database under the `production` profile — Flyway on,
`ddl-auto: validate` on, so any mismatch between this file and the new entities fails the boot.
Follow with a write, since validation only proves the schema's shape.

## Rollout

The two columns added to `tab_entries` are nullable with no default, so the `ALTER` does not rewrite
the table and every existing row simply has no series link. Nothing existing changes behaviour.

`tabmates.recurring-entries.enabled` ships **on**, so the sweep starts running as soon as this is
deployed. That is safe on an empty feature — with no series in the table the sweep finds no
candidates and returns — but it does mean the switch is a kill switch rather than a rollout gate.

Turning it off is safe at any time: sweeps stop, mutating endpoints return
`503 RECURRING_ENTRIES_DISABLED`, and occurrences already written stay ordinary entries that need
nothing from the recurrence machinery to read, edit or delete. Turning it back on resumes from each
rule's `materialized_slot_count`, so a disabled stretch is caught up rather than skipped — which is
what `cap_occurrences` and `cap_months` are there to bound.

Two limits worth knowing before enabling anywhere busy:

- `max-active-series-per-user` (default 10) caps how many active schedules one member may own across
  all their groups. A series is a standing instruction to write into other people's ledgers, so the
  count is bounded; ending one frees its slot immediately.
- `sweep-cron` defaults to every two hours. A series still yields at most one occurrence a day — the
  cadence exists to shrink the gap between a due date and the entry appearing, and to give a large
  backlog several attempts a day rather than one.
