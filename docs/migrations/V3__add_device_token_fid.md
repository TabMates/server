# V3__add_device_token_fid.sql

**Migration file:** `app/src/main/resources/db/migration/V3__add_device_token_fid.sql`

## Summary

firebase-admin 9.10.0 deprecated targeting a message by FCM registration token
(`Message.Builder.setToken`) in favor of the Firebase Installation ID (`setFid`). Clients now register
their FID; builds released before that only know their token and keep working through a token
fallback until `min-supported` moves past them.

| Table | Column / constraint | Change |
|---|---|---|
| `notification_service.device_tokens` | `fid VARCHAR(255)` | added, nullable |
| `notification_service.device_tokens` | `token` | `NOT NULL` dropped |
| `notification_service.device_tokens` | `idx_device_tokens_fid` | `UNIQUE (fid)` |
| `notification_service.device_tokens` | `device_tokens_target_check` | `token IS NOT NULL OR fid IS NOT NULL` |

## Notes

- **Why `token` becomes nullable.** Firebase's client guidance is to not use the FID and the
  deprecated registration-token APIs side by side, so a migrated client may register with an FID
  alone. The check constraint keeps every row sendable.
- **Expand only.** Nothing is backfilled or dropped: existing rows are token-only and are upgraded in
  place the next time that installation registers with an FID (`PushNotificationService.registerDevice`
  matches by FID first, then by token).
- **Rollback is safe only until the first FID-only row exists.** The previous image maps `token` as
  a non-null `String`, so loading a row with a null token throws, and it fails the whole fan-out for
  every group that device's user is in. To roll back after FID clients have registered, delete those
  rows first (`DELETE FROM notification_service.device_tokens WHERE token IS NULL`). Their devices
  just stop getting pushes until they register again.
- **Contract later.** Once `min-supported` excludes every pre-FID build and no row lacks an `fid`, a
  later migration can make `fid` `NOT NULL` and drop `token`, together with the `setToken` fallback in
  `FirebasePushNotificationService`.
