# V2__add_inactivity_retention.sql

Backs the inactivity-based account-retention sweep: accounts nobody has signed in to for
`tabmates.account-retention.inactivity-threshold-days` are deleted, with registered users warned by
email `warning-lead-time-days` beforehand. Both are configurable and default to 730 and 30 — the
numbers used in the examples below are those defaults, not fixed policy.

## What changed

- `user_service.users_registered.deletion_warning_sent_at TIMESTAMPTZ` (nullable)
- `idx_users_registered_last_signed_in_at` on `user_service.users_registered (last_signed_in_at)`
- `idx_users_anonymous_last_signed_in_at` on `user_service.users_anonymous (last_signed_in_at)`

## Why a column and not a table

Eligibility is derived from `last_signed_in_at` at query time, so there is nothing to schedule and
nothing to unwind: signing in bumps that column and the account simply stops matching the candidate
query. A `pending_inactivity_deletions` table would have to store a `scheduled_deletion_at` that is
fully derivable from data we already have, and that stored value would drift the moment the threshold
is ever retuned — a recomputed one never can.

That leaves exactly one thing state is actually needed for: not re-sending the warning email on all
thirty days of the grace period. One nullable timestamp covers it. `RegisteredUserRepository.touchLastSignedInAt`
clears it in the same UPDATE that records the sign-in, so cancelling a pending deletion costs the hot
sign-in path no extra write, and a warning from a previous dormancy stretch is voided rather than
left lying around to be reasoned about later.

`users_anonymous` gets no such column. Guests have no email address, so they are never warned — they
are deleted at the same threshold, silently.

Nothing persists the threshold or the lead time either, for the same reason: they are read from
config on every sweep, so retuning them takes effect immediately instead of leaving a generation of
rows carrying dates computed under the old policy.

## Why the indexes

`last_signed_in_at` was declared in V1 and has been written on every sign-in ever since, but until
now **no query read it**, so neither table was indexed on it. Both retention passes range-scan it
(`< cutoff`), and the warning pass additionally filters `deletion_warning_sent_at IS NULL`.

## Verifying

Dev does not run Flyway (`application-dev.yml` keeps it off with `ddl-auto: update`), so the compose
stack is what exercises this file:

```bash
docker compose -f docker-compose.yml -f docker-compose.build.yml down -v
docker compose -f docker-compose.yml -f docker-compose.build.yml up --build
```

`down -v` forces a genuinely empty database under the `production` profile — Flyway on,
`ddl-auto: validate` on, so a mismatch between this file and `RegisteredUserEntity` fails the boot.
Follow with a write, since validation only proves the schema's shape:

```bash
curl -s -X POST -H 'x-api-key: local-api-key' -H 'Content-Type: application/json' \
  -d '{"username":"smoketest"}' http://localhost:8080/api/auth/register-anonymous
```

## Rollout

The migration is inert on its own: it adds a column and two indexes, and nothing reads them until
`tabmates.account-retention.enabled` is turned on (env: `TABMATES_ACCOUNT_RETENTION_ENABLED`). The
sweep ships **off**, so this file can be deployed well ahead of enabling the policy — and the
candidate set can be checked straight from SQL first, since eligibility is just a predicate on
`last_signed_in_at`. Substitute the configured threshold for the `730` below:

```sql
SELECT count(*) FROM user_service.users_registered WHERE last_signed_in_at < now() - interval '730 days';
SELECT count(*) FROM user_service.users_anonymous  WHERE last_signed_in_at < now() - interval '730 days';
```
