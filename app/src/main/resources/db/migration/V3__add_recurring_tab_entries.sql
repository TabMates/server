-- V3__add_recurring_tab_entries.sql
-- Recurring entries: a stored template plus a repetition rule that a sweeper turns into
-- ordinary tab_entries rows. Everything here lives in group_service and cascades from groups.id, so
-- GroupService.deleteGroupAndCleanup needs no new manual cleanup call — unlike tab_entry_history,
-- which stays the one table deleted by hand.

-- The stable identity of a repetition. Survives every "this and future" edit, so a skipped date and
-- a materialized occurrence can both key off it forever.
CREATE TABLE group_service.recurring_series
(
    id                 UUID        NOT NULL PRIMARY KEY,
    group_id           UUID        NOT NULL REFERENCES group_service.groups (id) ON DELETE CASCADE,
    entry_type         VARCHAR(12) NOT NULL,
    is_active          BOOLEAN     NOT NULL DEFAULT TRUE,
    -- The template is broken and a human must fix it: a payer or split participant left the group.
    -- Set by the sweeper, cleared by a successful "this and future" edit. NOT used for hitting the
    -- per-run cap — that needs no flag, the slot cursor alone lets the next run continue.
    needs_attention    BOOLEAN     NOT NULL DEFAULT FALSE,
    created_at         TIMESTAMPTZ NOT NULL,
    created_by_user_id UUID        NOT NULL REFERENCES group_service.group_participants (user_id),
    -- Rolls up any change to this series OR to its rules, exceptions and materialization progress,
    -- the same way groups.updated_at rolls up membership changes it does not itself own. Bumped
    -- explicitly by every service method that touches a child row: JPA dirty checking only bumps the
    -- entity whose own columns changed, so @UpdateTimestamp would silently miss most edits.
    updated_at         TIMESTAMPTZ NOT NULL,
    CONSTRAINT recurring_series_entry_type_check
        CHECK (entry_type IN ('EXPENSE', 'INCOME', 'SETTLEMENT'))
);

CREATE INDEX idx_recurring_series_group_id
    ON group_service.recurring_series (group_id);
-- Backs the per-member quota on active series, checked on every create.
CREATE INDEX idx_recurring_series_created_by_user_id
    ON group_service.recurring_series (created_by_user_id);
-- Delta sync (GET /api/sync?since=) range-scans this.
CREATE INDEX idx_recurring_series_group_id_updated_at
    ON group_service.recurring_series (group_id, updated_at);
-- The sweeper's paged candidate scan. Partial, so parked and finished series cost nothing.
CREATE INDEX idx_recurring_series_sweep_candidates
    ON group_service.recurring_series (id)
    WHERE is_active AND NOT needs_attention;

-- One row per template revision, append-only. A "this and future" edit closes the current rule
-- (until_date = effective_from - 1 day) and inserts the next sequence_no rather than mutating in
-- place, so the slot cursor and the series identity both stay stable across edits. Materialization
-- only ever reads the LATEST rule; superseded rows are frozen history.
CREATE TABLE group_service.recurring_rules
(
    id                      UUID           NOT NULL PRIMARY KEY,
    series_id               UUID           NOT NULL REFERENCES group_service.recurring_series (id) ON DELETE CASCADE,
    sequence_no             INTEGER        NOT NULL,
    title                   VARCHAR(255)   NOT NULL,
    description             VARCHAR(256)   NOT NULL,
    amount                  NUMERIC(19, 4) NOT NULL,
    currency                VARCHAR(3)     NOT NULL,
    -- Fallback only. Each occurrence gets a rate resolved at materialization time; this is what it
    -- falls back to when that lookup fails, so a sweep never blocks on the currency API.
    exchange_rate           NUMERIC(19, 8),
    paid_by_user_id         UUID           NOT NULL REFERENCES group_service.group_participants (user_id),
    -- The money recipient; set for SETTLEMENT series only, mirroring tab_entries.
    received_by_user_id     UUID           REFERENCES group_service.group_participants (user_id),
    freq                    VARCHAR(10)    NOT NULL,
    interval_count          INTEGER        NOT NULL,
    -- The anchor every slot date is computed from, and the first slot. Validated as not in the past
    -- at creation; there is no backfill of history.
    start_date              DATE           NOT NULL,
    until_date              DATE,
    occurrence_count        INTEGER,
    -- Resume cursor: how many rule SLOTS have been consumed, counting skipped ones. A slot index
    -- rather than a date, so "a skipped occurrence still uses up one of the rule's N" and resuming
    -- after a capped run are both plain integer arithmetic.
    materialized_slot_count INTEGER        NOT NULL DEFAULT 0,
    created_at              TIMESTAMPTZ    NOT NULL,
    created_by_user_id      UUID           NOT NULL REFERENCES group_service.group_participants (user_id),
    CONSTRAINT recurring_rules_freq_check
        CHECK (freq IN ('DAILY', 'WEEKLY', 'MONTHLY', 'YEARLY')),
    CONSTRAINT recurring_rules_interval_check
        CHECK (interval_count > 0),
    -- UNTIL and COUNT are alternative end conditions, never both; neither set means "never ends".
    CONSTRAINT recurring_rules_end_check
        CHECK (until_date IS NULL OR occurrence_count IS NULL),
    CONSTRAINT recurring_rules_occurrence_count_check
        CHECK (occurrence_count IS NULL OR occurrence_count > 0),
    CONSTRAINT recurring_rules_slot_count_check
        CHECK (materialized_slot_count >= 0),
    CONSTRAINT uq_recurring_rules_series_sequence
        UNIQUE (series_id, sequence_no)
);

CREATE INDEX idx_recurring_rules_series_id
    ON group_service.recurring_rules (series_id);
-- Every participant reference gets one. Postgres indexes the referenced side of a foreign key, not
-- the referencing side, so without these both deleting a claimed placeholder and the constraint
-- check that guards that delete sequentially scan this table.
CREATE INDEX idx_recurring_rules_paid_by_user_id
    ON group_service.recurring_rules (paid_by_user_id);
CREATE INDEX idx_recurring_rules_received_by_user_id
    ON group_service.recurring_rules (received_by_user_id);
CREATE INDEX idx_recurring_rules_created_by_user_id
    ON group_service.recurring_rules (created_by_user_id);

-- Mirrors tab_entry_splits exactly, and is copied verbatim into each materialized occurrence.
-- Empty for SETTLEMENT series.
CREATE TABLE group_service.recurring_template_splits
(
    id              UUID           NOT NULL PRIMARY KEY,
    rule_id         UUID           NOT NULL REFERENCES group_service.recurring_rules (id) ON DELETE CASCADE,
    participant_id  UUID           NOT NULL REFERENCES group_service.group_participants (user_id),
    split_type      VARCHAR(255)   NOT NULL,
    -- The raw input (percent, share count, exact amount) and what it resolved to in money.
    -- resolved_amount is validated against the rule's amount once at creation and then copied, never
    -- recomputed per occurrence: the amount is fixed per rule, so there is nothing to reconcile later.
    value           NUMERIC(19, 4) NOT NULL,
    resolved_amount NUMERIC(19, 4) NOT NULL,
    CONSTRAINT recurring_template_splits_split_type_check
        CHECK (split_type IN ('EQUAL', 'EXACT_AMOUNT', 'PERCENTAGE', 'SHARES'))
);

CREATE INDEX idx_recurring_template_split_rule_id
    ON group_service.recurring_template_splits (rule_id);
CREATE INDEX idx_recurring_template_split_participant_id
    ON group_service.recurring_template_splits (participant_id);

-- A single skipped future occurrence. Keyed off the series rather than the rule, because a skip
-- recorded today must still apply after a later "this and future" edit swaps the rule underneath it.
CREATE TABLE group_service.recurring_exceptions
(
    id                 UUID        NOT NULL PRIMARY KEY,
    series_id          UUID        NOT NULL REFERENCES group_service.recurring_series (id) ON DELETE CASCADE,
    occurrence_date    DATE        NOT NULL,
    created_at         TIMESTAMPTZ NOT NULL,
    created_by_user_id UUID        NOT NULL REFERENCES group_service.group_participants (user_id),
    CONSTRAINT uq_recurring_exceptions_series_date
        UNIQUE (series_id, occurrence_date)
);

CREATE INDEX idx_recurring_exceptions_series_id
    ON group_service.recurring_exceptions (series_id);
CREATE INDEX idx_recurring_exceptions_created_by_user_id
    ON group_service.recurring_exceptions (created_by_user_id);

-- Link a materialized entry back to the slot that produced it. recurring_occurrence_date is
-- deliberately separate from entry_date: a materialized occurrence is an ordinary entry whose
-- entry_date the user may freely edit, and that edit must not reopen its slot for regeneration.
ALTER TABLE group_service.tab_entries
    ADD COLUMN recurring_series_id       UUID REFERENCES group_service.recurring_series (id) ON DELETE CASCADE,
    ADD COLUMN recurring_occurrence_date DATE;

ALTER TABLE group_service.tab_entries
    ADD CONSTRAINT tab_entries_recurring_link_check
        CHECK ((recurring_series_id IS NULL) = (recurring_occurrence_date IS NULL));

-- What makes a duplicate occurrence structurally impossible, whether the sweeper or a client
-- promoting an offline "ghost" row gets there first. Deliberately NOT filtered by deleted_at: a
-- soft-deleted occurrence keeps its slot claimed forever, so an entry the user deleted on purpose
-- can never be regenerated by a later sweep.
CREATE UNIQUE INDEX uq_tab_entries_recurring_series_occurrence
    ON group_service.tab_entries (recurring_series_id, recurring_occurrence_date)
    WHERE recurring_series_id IS NOT NULL;

-- History rows snapshot every other column on the entry, so these two follow. No FK: the history
-- table is immutable audit data and deliberately keeps almost all user/entity columns as plain UUIDs.
ALTER TABLE group_service.tab_entry_history
    ADD COLUMN recurring_series_id       UUID,
    ADD COLUMN recurring_occurrence_date DATE;
