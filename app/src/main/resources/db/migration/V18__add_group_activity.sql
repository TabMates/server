-- V18__add_group_activity.sql
-- Adds the append-only group activity log behind GET /api/activity and the ACTIVITY_EVENT websocket
-- message. The server already recorded the truth about tab-entry changes in tab_entry_history but
-- exposed none of it, group_membership_history was never written to at all, and renames/currency
-- changes had no history beyond groups.updated_at — so the client fabricated an activity feed from
-- current state, collapsing three edits into one row and losing a deleted entry's whole life story.
--
-- group_activity is a stream of EVENTS, not a snapshot store. tab_entry_history stays exactly as it
-- is (state after each change, keyed by version); this table records what happened, including
-- membership and group-metadata changes that have no entry at all, in one order a fully-offline
-- client can mirror end to end with a single cursor.
--
-- WHY THERE ARE NO FOREIGN KEYS ON THE USER/ENTRY ID COLUMNS
-- tab_entry_history.changed_by_user_id does foreign-key group_participants, and that FK is the sole
-- reason TabEntryHistoryRepository.deleteByGroupId exists and has to be called by hand from
-- GroupService.deleteGroupAndCleanup: without it the history rows keep the group's participants
-- un-deletable. Repeating that here would add a second manual cleanup step and a second way to
-- block participant removal. Instead group_id cascades from groups, actor_user_id / target_user_id /
-- tab_entry_id are plain UUIDs, and target_username is denormalized so a row still renders after the
-- participant is gone (a claimed placeholder, an erased account). Account deletion overwrites
-- target_username — see GroupParticipantService.anonymizeOrDeleteParticipant.
--
-- seq is the client's cursor. It is a BIGSERIAL, so it is assigned at INSERT and can be handed out
-- in a different order than transactions commit; GroupActivityService takes a global
-- pg_advisory_xact_lock before inserting so seq order and commit order match and a polling client
-- can never skip a row. seq is monotonic but not gapless (a rolled-back transaction burns a value),
-- which is harmless for a `seq > since` cursor.
--
-- The UNIQUE constraint on seq already creates the index the cursor needs, so there is deliberately
-- no separate index on (seq) — only the composite (group_id, seq) is added.

SET search_path = group_service;

CREATE TABLE group_activity
(
    id              UUID           NOT NULL PRIMARY KEY,
    seq             BIGSERIAL      NOT NULL UNIQUE,
    group_id        UUID           NOT NULL REFERENCES groups (id) ON DELETE CASCADE,
    -- Display only; ordering is always by seq.
    occurred_at     TIMESTAMPTZ    NOT NULL,
    actor_user_id   UUID           NOT NULL,
    type            VARCHAR(32)    NOT NULL,
    -- Set for ENTRY_*.
    tab_entry_id    UUID,
    entry_type      VARCHAR(12),
    -- Snapshots at event time, so "Bo deleted 'Pizza' (12.00 EUR)" still reads correctly after a
    -- later rename or after the entry is gone.
    entry_title     VARCHAR(255),
    amount          NUMERIC(19, 4),
    currency        VARCHAR(3),
    -- Set for MEMBER_*.
    target_user_id  UUID,
    target_username VARCHAR(255),
    entry_version   INT
);

CREATE TABLE group_activity_change
(
    id          UUID         NOT NULL PRIMARY KEY,
    activity_id UUID         NOT NULL REFERENCES group_activity (id) ON DELETE CASCADE,
    field       VARCHAR(32)  NOT NULL,
    -- 512 rather than 255: the longest value that can appear is a tab entry's 256-char description.
    -- Both NULL for the SPLITS field, which is a "distribution changed" flag rather than a diff.
    old_value   VARCHAR(512),
    new_value   VARCHAR(512)
);

-- The feed query: everything in one of the user's groups above their cursor, in seq order.
CREATE INDEX idx_group_activity_group_seq ON group_activity (group_id, seq);
CREATE INDEX idx_group_activity_change_activity ON group_activity_change (activity_id);

-- ---------------------------------------------------------------------------------------------
-- Backfill
--
-- ORDER BY occurred_at is the load-bearing part: BIGSERIAL is assigned as rows are inserted, so
-- inserting entry events and group creations together in one chronologically sorted statement is
-- what makes the generated seq values chronological AND puts each group's GROUP_CREATED before that
-- group's own entries. This cannot be corrected later without renumbering every client's cursor.
--
-- group_membership_history is empty (nothing ever wrote to it), so historical joins and leaves are
-- simply absent rather than synthesized.
-- ---------------------------------------------------------------------------------------------

INSERT INTO group_activity (id, group_id, occurred_at, actor_user_id, type,
                            tab_entry_id, entry_type, entry_title, amount, currency, entry_version)
SELECT gen_random_uuid(),
       group_id,
       occurred_at,
       actor_user_id,
       type,
       tab_entry_id,
       entry_type,
       entry_title,
       amount,
       currency,
       entry_version
FROM (SELECT h.group_id,
             h.changed_at          AS occurred_at,
             h.changed_by_user_id  AS actor_user_id,
             CASE h.change_type
                 WHEN 'CREATED' THEN 'ENTRY_CREATED'
                 WHEN 'UPDATED' THEN 'ENTRY_UPDATED'
                 WHEN 'DELETED' THEN 'ENTRY_DELETED'
                 END               AS type,
             h.tab_entry_id,
             h.entry_type,
             h.title               AS entry_title,
             h.amount,
             h.currency,
             h.version             AS entry_version
      FROM tab_entry_history h
      UNION ALL
      SELECT g.id,
             g.created_at,
             g.creator_id,
             'GROUP_CREATED',
             NULL::UUID,
             NULL::VARCHAR(12),
             NULL::VARCHAR(255),
             NULL::NUMERIC(19, 4),
             NULL::VARCHAR(3),
             NULL::INT
      FROM groups g) AS backfill
ORDER BY occurred_at;

-- Historical ENTRY_UPDATED diffs, reconstructed by comparing each history row against the previous
-- version of the same entry. Best-effort by design: prev_version IS NOT NULL restricts this to rows
-- that actually have a predecessor, so a field whose previous value cannot be determined produces no
-- change row rather than a wrong one. SPLITS is deliberately not reconstructed from the
-- splits_snapshot JSON — a missing flag on old rows is acceptable, a wrong one is not.
--
-- The join back onto group_activity is safe because tab_entries.version is an optimistic-locking
-- counter, so (tab_entry_id, version) identifies exactly one history row and therefore one
-- ENTRY_UPDATED activity row.
WITH versioned AS (SELECT h.tab_entry_id,
                          h.version,
                          h.change_type,
                          h.title,
                          h.description,
                          h.amount,
                          h.currency,
                          h.exchange_rate,
                          h.entry_date,
                          h.paid_by_user_id,
                          h.received_by_user_id,
                          LAG(h.version) OVER w             AS prev_version,
                          LAG(h.title) OVER w               AS prev_title,
                          LAG(h.description) OVER w         AS prev_description,
                          LAG(h.amount) OVER w              AS prev_amount,
                          LAG(h.currency) OVER w            AS prev_currency,
                          LAG(h.exchange_rate) OVER w       AS prev_exchange_rate,
                          LAG(h.entry_date) OVER w          AS prev_entry_date,
                          LAG(h.paid_by_user_id) OVER w     AS prev_paid_by_user_id,
                          LAG(h.received_by_user_id) OVER w AS prev_received_by_user_id
                   FROM tab_entry_history h
                   WINDOW w AS (PARTITION BY h.tab_entry_id ORDER BY h.version)),
     diffs AS (SELECT v.tab_entry_id,
                      v.version,
                      d.field,
                      d.old_value,
                      d.new_value
               FROM versioned v
                        CROSS JOIN LATERAL (
                   -- PAID_BY / RECEIVED_BY stay raw user ids: the client resolves display names from
                   -- its own participant table, so a later rename cannot make an old row lie.
                   VALUES ('TITLE', v.prev_title::TEXT, v.title::TEXT),
                          ('DESCRIPTION', v.prev_description::TEXT, v.description::TEXT),
                          ('AMOUNT', v.prev_amount::TEXT, v.amount::TEXT),
                          ('CURRENCY', v.prev_currency::TEXT, v.currency::TEXT),
                          ('EXCHANGE_RATE', v.prev_exchange_rate::TEXT, v.exchange_rate::TEXT),
                          ('ENTRY_DATE', v.prev_entry_date::TEXT, v.entry_date::TEXT),
                          ('PAID_BY', v.prev_paid_by_user_id::TEXT, v.paid_by_user_id::TEXT),
                          ('RECEIVED_BY', v.prev_received_by_user_id::TEXT, v.received_by_user_id::TEXT)
                   ) AS d(field, old_value, new_value)
               WHERE v.change_type = 'UPDATED'
                 AND v.prev_version IS NOT NULL
                 AND d.old_value IS DISTINCT FROM d.new_value)
INSERT
INTO group_activity_change (id, activity_id, field, old_value, new_value)
SELECT gen_random_uuid(),
       a.id,
       d.field,
       d.old_value,
       d.new_value
FROM diffs d
         JOIN group_activity a
              ON a.tab_entry_id = d.tab_entry_id
                  AND a.entry_version = d.version
                  AND a.type = 'ENTRY_UPDATED';
