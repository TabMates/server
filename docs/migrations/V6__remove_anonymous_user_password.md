# V6 – Remove `hashed_password` from anonymous users

**Migration file:** `V6__remove_anonymous_user_password.sql`

## Summary

Drops the `hashed_password` column from `user_service.users_anonymous`.

Anonymous users no longer have a password. Registration via `POST /api/auth/register-anonymous` now returns
an `AuthenticatedUser` directly (access token + refresh token), eliminating the need for a separate anonymous
login step and therefore for any stored credential.

## Affected column

| Table                          | Column            | Type   | Nullable | Default |
|--------------------------------|-------------------|--------|----------|---------|
| `user_service.users_anonymous` | `hashed_password` | `TEXT` | –        | –       |

## Notes

- The `POST /api/auth/login-anonymous` endpoint has been removed entirely.
- `AnonymousUserEntity` no longer contains a `hashedPassword` field.
- `LoginAnonymousRequest` DTO has been deleted.

