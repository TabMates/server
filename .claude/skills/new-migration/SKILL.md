---
name: new-migration
description: >
  Add a Flyway database migration to TabMates Server. Use whenever a schema change is
  needed — new table/column/index, column type change, data backfill. Triggers:
  "add migration", "new migration", "schema change", "add column", "flyway".
---

# New Flyway Migration

1. **Pick the next version number**: list `app/src/main/resources/db/migration/` and use the highest `V{n}` + 1. Never renumber or edit an existing migration — Flyway checksums are validated in production. `V1__initial_schema.sql` is the baseline.
2. **Write the SQL** as `V{n}__{snake_case_description}.sql` in that directory.
   - Always schema-qualify tables: `user_service.*`, `group_service.*`, `notification_service.*` (one schema per module).
   - **Only assume what an earlier migration created.** Never a table that merely exists in dev — `ddl-auto: update` creates anything an entity declares there, production creates nothing.
   - Add indexes for new columns used in query filters/cursors.
   - If the table participates in `/api/sync`, changes must bump the row's `updated_at` cursor (`groups.updated_at` + `idx_groups_updated_at` is the existing pattern).
3. **Keep the JPA entity in sync** (`{module}/…/infra/database/entities/`). Production runs `ddl-auto: validate`, so any entity/DDL mismatch crashes on boot. Dev runs `ddl-auto: update`, which silently papers over mismatches — don't trust dev startup as validation.
4. **Write the companion doc** `docs/migrations/V{n}__{same_description}.md`: title, a `**Migration file:**` line, `## Summary`, a table of the affected tables/columns, and `## Notes` on related code changes. Explain *why*, not what the SQL already says — anything that explains a specific table belongs in a comment on that table instead, where it cannot drift.
5. **Verify**: `./gradlew build` green, plus a real fresh-database run — dev doesn't execute migrations at all:
   ```bash
   docker compose -f docker-compose.yml -f docker-compose.build.yml down -v
   docker compose -f docker-compose.yml -f docker-compose.build.yml up --build
   ```
   Empty volume, `production` profile, Flyway on, `ddl-auto: validate` on. The build override is required: plain `docker compose up` pulls a released image from GHCR and would not contain your new migration. Then write something (`POST /api/auth/register-anonymous` with `x-api-key`), because validation checks the schema's shape, not that it accepts data.
