# V14 – Add pending email change support

**Migration file:** `V14__add_pending_email_change.sql`

## Summary

Adds the columns backing the new change-email flow (`POST /api/auth/change-email`):
the requested new address is stored as `pending_email` and only swapped into
`users_registered.email` after the user confirms it via the verification link
(`GET /api/auth/verify?token=…`). The shared `email_verification_tokens` table gains a
`purpose` discriminator (`ACCOUNT_VERIFICATION` | `EMAIL_CHANGE`) so both token kinds can
coexist for the same user without invalidating each other, plus its own `pending_email`
column pinning the target address at request time.

## Affected columns

| Table                                     | Column          | Type           | Nullable | Default                  |
|-------------------------------------------|-----------------|----------------|----------|--------------------------|
| `user_service.users_registered`           | `pending_email` | `VARCHAR(255)` | yes      | –                        |
| `user_service.email_verification_tokens`  | `purpose`       | `VARCHAR(32)`  | no       | `'ACCOUNT_VERIFICATION'` |
| `user_service.email_verification_tokens`  | `pending_email` | `VARCHAR(255)` | yes      | –                        |

## Notes

- `RegisteredUserEntity` gains `pendingEmail: String?`.
- `EmailVerificationTokenEntity` gains `purpose: EmailVerificationTokenPurpose` (string enum)
  and `pendingEmail: String?`; existing rows all become `ACCOUNT_VERIFICATION` via the default,
  which is correct since the table only ever served account verification before.
- `EmailVerificationTokenRepository.invalidateActiveTokensForUser` is now scoped by purpose.
- On confirm, `EmailVerificationService.verifyEmail` swaps the email, clears `pending_email`,
  deletes the user's refresh tokens (session kill), and publishes `UserEvent.EmailUpdated`.
