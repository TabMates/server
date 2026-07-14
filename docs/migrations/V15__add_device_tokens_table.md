# V15 – Add device tokens table

**Migration file:** `V15__add_device_tokens_table.sql`

## Summary

First migration for `notification_service.device_tokens`, the table backing Firebase
push-notification device registration (`POST /api/notification/register`,
`DELETE /api/notification/{token}`). The table previously existed only through dev's
`ddl-auto: update`; production validates the schema against Flyway state, so this closes
a gap that would crash a fresh production boot. It also introduces the `locale` column:
clients send a BCP-47 language tag on registration and the server renders push content
(en/de) per device.

## Affected table

| Table                                  | Column       | Type           | Nullable | Default |
|----------------------------------------|--------------|----------------|----------|---------|
| `notification_service.device_tokens`   | `id`         | `BIGINT` (identity) | no  | identity |
| `notification_service.device_tokens`   | `user_id`    | `UUID`         | no       | –       |
| `notification_service.device_tokens`   | `token`      | `VARCHAR(255)` | no       | –       |
| `notification_service.device_tokens`   | `platform`   | `VARCHAR(255)` | no       | –       |
| `notification_service.device_tokens`   | `locale`     | `VARCHAR(35)`  | no       | `'en'`  |
| `notification_service.device_tokens`   | `created_at` | `TIMESTAMPTZ`  | no       | `now()` |

Indexes: `idx_device_tokens_token` (unique, on `token`), `idx_device_tokens_user_id` (on `user_id`).

## Notes

- Mirrors `DeviceTokenEntity` exactly (`notification/…/infra/database/entities/DeviceTokenEntity.kt`),
  which gains `locale: String = "en"` in the same change.
- `platform` is a string enum; `PlatformEntity` grows from `ANDROID` to
  `ANDROID | IOS | DESKTOP | WEB`.
- `PushNotificationService.registerDevice` is an upsert keyed on `token`: re-registration now
  refreshes `user_id`, `platform`, and `locale` (clients re-register on login and on language change).
- Rows created before this migration (dev only) get `locale = 'en'` via the column default.
