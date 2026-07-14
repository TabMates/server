# V16 – Allow the `DELETED` participant type

**Migration file:** `V16__allow_deleted_participant_type.sql`

## Summary

Widens the `group_service.group_participants.user_type` check constraint to include a fourth value,
`DELETED`.

Account deletion (`DELETE /api/auth/account`) removes the user from every group but **keeps** their
`group_participants` row, because tab entries and splits FK-reference it and other members' balances
depend on that history. The retained row is anonymized (`username = "<name> (deleted account)"`,
`email = NULL`) and marked `DELETED`. Hibernate originally generated the check constraint with only
`REGISTERED`, `ANONYMOUS`, `PLACEHOLDER`, so the anonymize write fails without this migration.
Production runs `ddl-auto: validate`, which does not regenerate check constraints, so the change must
ship as an explicit migration.

## Affected column

| Table                             | Column      | Change                                              |
|-----------------------------------|-------------|-----------------------------------------------------|
| `group_service.group_participants`| `user_type` | Check constraint now also permits `DELETED`         |

## Notes

- Enum kept in sync in `UserTypeDatabase` (entity), `UserType` (domain) and `UserTypeDto` (api), plus
  the exhaustive `when` mappers in `GroupMappers.kt` and `TabEntryDtoMappers.kt`.
- The anonymize/leave-all-groups cleanup runs in `TabGroupUserEventListener` on `UserEvent.Deleted`
  (`GroupService.removeUserFromAllGroups` + `GroupParticipantService.anonymizeParticipant`).
- No data backfill: existing rows keep their current type; `DELETED` is only written on future deletions.
