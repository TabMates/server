---
name: new-migration
description: >
  Add a Flyway database migration to TabMates Server. Use whenever a schema change is
  needed — new table/column/index, column type change, data backfill. Triggers:
  "add migration", "new migration", "schema change", "add column", "flyway".
---

# New Flyway Migration

1. **Pick the next version number**: list `app/src/main/resources/db/migration/` and use the highest `V{n}` + 1. Never renumber or edit an existing migration — Flyway checksums are validated in production.
2. **Write the SQL** as `V{n}__{snake_case_description}.sql` in that directory.
   - Always schema-qualify tables: `user_service.*`, `group_service.*`, `notification_service.*` (one schema per module).
   - Add indexes for new columns used in query filters/cursors (see `V11`, `V12` for examples).
   - If the table participates in `/api/sync`, changes must bump the row's `updated_at` cursor (see `V12__add_updated_at_to_groups.sql` — column + `idx_groups_updated_at` + trigger/app-side update).
3. **Keep the JPA entity in sync** (`{module}/…/infra/database/entities/`). Production runs `ddl-auto: validate`, so any entity/DDL mismatch crashes on boot. Dev runs `ddl-auto: update`, which silently papers over mismatches — don't trust dev startup as validation.
4. **Write the companion doc** `docs/migrations/V{n}__{same_description}.md`. Follow the existing format (see `V6__remove_anonymous_user_password.md`): title, `**Migration file:**` line, `## Summary`, affected table/column table, `## Notes` on related code changes.
5. **Verify**: `./gradlew build` green; if entities changed, check that the affected module's tests still pass.

Flyway is enabled only in the `production` profile; dev doesn't run migrations, so the SQL is exercised for the first time in production — review DDL extra carefully.
