# V1__initial_schema.sql

The complete schema as of the first version, and the first migration that has ever existed.

## Why this exists

The consequence was invisible for as long as every database was a survivor of that history, and
fatal the moment one was not. Deploying the image against an empty Postgres got as far as Flyway
creating the three schemas and then died on V2 with `relation "groups" does not exist`. Standing up
a new environment meant booting once with `ddl-auto: update` to bootstrap the tables by hand — a
manual step that was never written down, because nobody had needed it since the first deployment.

Dev never caught this: `application-dev.yml` keeps Flyway off and Hibernate on, so migration SQL was
first executed in production. That is still true, so the guard is now the compose stack — see below.

## What changed

`baseline-on-migrate` and `baseline-version` were removed from `application-production.yml` at the
same time. They existed to tell Flyway "the schema is already at V1, start at V2" — precisely the
crutch that let the missing V1 go unnoticed. With a migration set that builds from empty they are
worse than unnecessary: against a non-empty schema a baseline stamps the database as already
migrated and **skips V1 entirely**, and `ddl-auto: validate` then fails on the first missing table.

## How it was derived

Not by hand. An empty Postgres was booted with the dev profile (`ddl-auto: update`) so Hibernate
generated the schema from the entity classes, then `pg_dump --schema-only` captured it. That dump is
the entity model's own definition of the schema, which is exactly what production's
`ddl-auto: validate` checks against.

This file was then written out as readable SQL and verified by rebuilding a fresh database from it
and diffing against that reference, name-insensitively:

- **columns** — all 125 identical, including types and nullability
- **constraints** — identical (primary keys, uniques, foreign keys, enum check constraints)
- **indexes** — identical except two that Hibernate does not generate because no entity declares
  them, and which are deliberately kept: `idx_groups_updated_at` (backs the `GET /api/sync?since=`
  delta query, from the old V12) and `idx_pending_user_deletions_created_at` (drives
  `PendingUserDeletionSweeper`, from the old V17).

The diff also caught a real error before it shipped: an FK from `refresh_tokens.user_id` to
`users_registered(id)`, which looks obviously right and would have broken every anonymous session.
Anonymous users hold refresh tokens too, so that column points at either user table and carries no
FK — the reference dump had none, and that is why. The verification below now covers it.

## `pending_migrations`

Added while this file was still unreleased, so it went in here rather than a V2 — the baseline has
never been applied anywhere, and the first release is expected to be breaking.

It holds a guest's request to become a registered account until the emailed link is clicked.
Migrating at request time instead is what the table exists to avoid: that writes an unverified
address onto an account whose only credential *was* the session, and since `AuthService.login`
refuses unverified accounts, a typo strands the account and every group in it with no way back — a
guest has no password to fall back on. Deferring the swap to redemption costs a mistyped address one
re-submit and never interrupts the session.

`user_id` is the primary key, so re-requesting replaces the row and kills the previous link. Like
`refresh_tokens.user_id` it carries **no foreign key**, and for a sharper reason than that table's:
it points at `users_anonymous`, and it has to stay readable across the exact statement pair that
deletes that row and re-inserts it into `users_registered` under the same id. `AccountMigrationService`
sweeps expired rows daily at 3 AM alongside the three other token cleanups; `UserProfileService`
deletes the row when the guest deletes their account, so an outstanding link cannot resurrect it.

## Verifying a change to this file

Because dev does not run Flyway, the compose stack is the only thing that exercises this file
before a tag:

```bash
docker compose -f docker-compose.yml -f docker-compose.build.yml down -v
docker compose -f docker-compose.yml -f docker-compose.build.yml up --build
```

`down -v` drops the volume, so the server comes up against a genuinely empty database under the
`production` profile — Flyway on, `ddl-auto: validate` on. If it reports healthy, a fresh deployment
works. The build override is what makes this a test of your working tree: plain `docker compose up`
pulls a released image from GHCR, which by definition cannot contain an unreleased migration. Follow it with a write, because validation only proves the shape of the schema, not that it
accepts data:

```bash
curl -s -X POST -H 'x-api-key: local-api-key' -H 'Content-Type: application/json' \
  -d '{"username":"smoketest"}' http://localhost:8080/api/auth/register-anonymous
```

That one call writes to `users_anonymous`, `refresh_tokens` and `group_participants` — the path the
bogus foreign key above would have broken.

## Adding migrations after this

Normally, as before: the next one is `V2__{description}.sql` plus a companion doc in
`docs/migrations/`, and an applied migration is never edited or renumbered — Flyway validates
checksums in production. The rule this file exists to enforce: **a migration may only assume what
earlier migrations created.** Never a table Hibernate happens to have made in dev, where
`ddl-auto: update` will silently create anything an entity declares and production will not.
