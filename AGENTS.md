# AGENTS.md

## Project Overview

TabMates Server is a **Kotlin/Spring Boot 4** monorepo backend for collaborative expense splitting. It uses a **multi-module Gradle build** where each module is an in-process library (not a separate microservice), but modules communicate asynchronously via **RabbitMQ** for cross-cutting concerns.

## Module Architecture

```
app/          → Spring Boot entry point, security config, application YAML profiles, Flyway migrations (app/src/main/resources/db/migration/)
common/       → Shared types, events, JWT service, RabbitMQ config, exception handling
user/         → Auth (register/login/anonymous), JWT filter, API key filter, rate limiting, email verification, password reset, user profile (change username/password)
tabgroup/     → Groups (with title+description), expenses (TabEntry with history), splits, recurring series, WebSocket real-time updates
notification/ → Email sending via Thymeleaf templates + push notifications via Firebase (FCM); listens to user events AND tabgroup events; device token management
build-logic/  → Gradle convention plugins (tabmates.kotlin-common, tabmates.ktlint, tabmates.spring-boot-service, tabmates.spring-boot-app)
```

**Dependency flow:** `app` depends on all modules; `user`, `tabgroup`, `notification` depend on `common`. Feature modules never depend on each other — they communicate via RabbitMQ events defined in `common/`.

> **Note:** Jackson 3 is in use — core and databind import from `tools.jackson.*`, not `com.fasterxml.jackson.databind`/`.core`. **Annotations are the exception:** Jackson 3 kept them at `com.fasterxml.jackson.annotation.*` (`@JsonTypeInfo`, `@JsonSubTypes`), so those imports are correct and must not be "fixed".

## Key Conventions

### Layered Package Structure (per module)
Each feature module follows `api/ → service/ → domain/ → infra/`:
- **`api/controllers/`** – REST controllers (`@RestController`), DTOs in `api/dto/`, mappers in `api/mappers/`
- **`api/exceptionhandling/`** – `@RestControllerAdvice` returning `mapOf("code" to "...", "message" to ...)` format
- **`service/`** – Business logic with `@Service`, `@Transactional`
- **`domain/model/`** – Pure Kotlin data classes (no JPA annotations)
- **`domain/exception/`** – Domain-specific exceptions
- **`infra/database/entities/`** – JPA `@Entity` classes (mutable `var` properties, nullable `id`)
- **`infra/database/mappers/`** – Extension functions named after the target type, `Entity.to<DomainType>()` (`GroupEntity.toGroup()`, `RegisteredUserEntity.toUser()`, `TabEntryEntity.toTabEntry()`) — grouped per aggregate in `<Thing>Mappers.kt`
- **`infra/database/repositories/`** – Spring Data JPA repositories
- **Other `infra/` sub-packages as needed** – `infra/messaging/` (RabbitMQ listeners), `infra/api/` (external HTTP clients, e.g. `CurrencyApiClient`), `infra/snapshot/`, `infra/converters/`, `infra/config/`; request validation lives in `api/validation/`
- **Topic sub-packages under `domain/` and `service/`** when a feature has enough moving parts to be worth grouping — `tabgroup/domain/recurrence/` (the pure occurrence generator and the FX seam), `tabgroup/service/recurrence/` and `user/service/retention/` (a `@Scheduled` driver plus the transactional unit of work it calls)

**Two mapper layers exist:** `infra/database/mappers/` (entity → domain) and `api/mappers/` (domain → DTO). Keep them separate.

### Domain Type Aliases
IDs are `typealias`es over `UUID` in `common/domain/type/` (e.g., `UserId`, `GroupId`, `TabEntryId`). Use these types instead of raw `UUID`.

### Event-Driven Communication
Modules communicate via RabbitMQ topic exchanges. Pattern:
1. Define event as a `sealed class` subtype of `TabMatesEvent` in `common/domain/events/`
2. Define routing keys as constants in a companion `*EventConstants` object
3. Publish via `EventPublisher.publish(event)` from `common/infra/messagequeue/`
4. Listen with `@RabbitListener(queues = [MessageQueues.QUEUE_NAME])` in the consuming module's `infra/messaging/`

Queue names live in `common/infra/messagequeue/MessageQueues.kt`; exchange/binding config in `RabbitMqConfig.kt`.

A removal publishes **two** events, `TabGroupEvent.ParticipantRemoved` (to the remaining members) and `TabGroupEvent.RemovedFromGroup` (to the removed user alone). That split is not redundancy: `PushContentRenderer` renders content once per locale for a whole recipient set, so a single event cannot address two audiences differently. Splitting the recipients is what lets one side read "Ann removed you" and the other "Ann removed Bo". Any future event needing per-audience wording has to do the same. Both validate their audience in `init` — a wrong recipient set here is a false statement to a real person, so it is rejected at construction *and* on deserialization rather than trusted from the producer.

Unlike the older `TabGroupEvent` call sites, these two are **not** published inline: `GroupService` raises a Spring `GroupParticipantRemovedEvent` and `GroupRemovalEventRelay` (`tabgroup/infra/messaging/`) sends them from `@TransactionalEventListener(AFTER_COMMIT)`, per the *Rules* below. The remaining inline publishes in `GroupService.addParticipantsToGroupInternal` and `TabEntryService` predate this and still violate that rule.

### Authentication
JWT-based stateless auth. The authenticated user's ID is accessed via `requestedUserId` (a top-level `val` from `common/api/util/RequestUserId.kt` that reads `SecurityContextHolder`). Public endpoints are whitelisted in `app/.../SecurityConfig.kt`.

Client-tiered gate, enforced by `ApiKeyFilter` (`user/api/config/ApiKeyFilter.kt`):
- **Native clients** must include an `x-api-key` header (except `/actuator/health`, `/actuator/metrics`, `/v3/api-docs`, `/swagger-ui`, `/api/auth/verify`, `/api/app-version`). The key is configured via `tabmates.api-key` (env: `TABMATES_API_KEY`; dev default: `"dev-api-key"`).
- **Browser (web) clients** from an allowed origin skip the key entirely — a static key is not secret in a browser bundle. The signal is a request `Origin` that matches `tabmates.cors.allowed-origins` (env: `TABMATES_CORS_ALLOWED_ORIGINS`), checked via `AllowedWebOrigins` (`user/api/config/AllowedWebOrigins.kt`); the same helper backs CORS. `Origin` is a browser-vs-native heuristic, not a hard boundary.

#### Guest → registered migration

`POST /api/auth/migrate-to-registered` is a **request, not an action**. It records the desired email and password in `user_service.pending_migrations`, mails a confirmation link and answers `202 {pendingEmail}` — `users_anonymous`, `users_registered` and `refresh_tokens` are all left exactly as they were. The migration happens when that link is redeemed, through the same `GET /api/auth/verify?token=` every other mail uses: `EmailVerificationService.verifyEmail` offers a token it does not own to `AccountMigrationService.confirmMigration` before calling it unknown, so one deep link covers every mail and the client needs one screen.

**The order is the whole point, and inverting it is a lockout.** Migrating up front writes an unproven address onto an account whose only credential *was* the session; `login()` refuses unverified accounts, so a mistyped address strands the account and every group in it with no password to recover through. Deferring the swap costs a typo one re-submit.

- **Redemption does not touch `refresh_tokens`** — same id, same credentials-holder, and the requester *is* the session holder. `AccountMigrationService` deliberately has no `RefreshTokenRepository` dependency so this cannot regress. This is the one place that differs from `confirmEmailChange`, which does revoke.
- `RegisteredUserRepository.insertWithId` writes `has_verified_email = true`: its only caller is redemption, which has just proven the address. It bypasses JPA, so every NOT NULL column must be listed in the SQL — the entity's Kotlin defaults and `@CreationTimestamp` do not apply.
- Two events, not one. `UserEvent.RequestAnonymousMigration` carries the token and is the only one that mails anything (`emails/migration-verification.html` — *not* `account-verification`, which claims an account that does not exist yet). `UserEvent.AnonymousToRegisteredMigrated` fires at redemption, carries no token, sends no mail, and is what flips `GroupParticipantEntity.userType` in `tabgroup`.
- Re-posting the same endpoint is the resend path (it replaces the row and invalidates the previous link), which is why it keeps `@IpRateLimit(10/hour)` rather than change-email's 3 and is wrapped in `EmailRateLimiter`.
- `GET /api/auth/account` returns `{user, pendingEmail}` so a client notices a confirmation clicked on another device. `pendingEmail` is one field for two things — a guest's migration target, a registered user's change-email target — because both mean "we mailed a link here".
- Deleting a guest account must drop their `pending_migrations` row, or an outstanding link re-creates the account as a registered user.

Abuse-prone unauthenticated endpoints (`register`, `register-anonymous`, `login`, `forgot-password`) carry `@TurnstileProtected`: browser requests must pass a Cloudflare Turnstile challenge (token in the `cf-turnstile-response` header, verified server-side; `tabmates.turnstile.*`, env `TABMATES_TURNSTILE_ENABLED`/`TABMATES_TURNSTILE_SECRET`). Native clients (no web `Origin`) are exempt — they are gated by the API key. IP/email rate limiting (`@IpRateLimit`, `EmailRateLimiter`, Redis-backed) is on in production (`tabmates.rate-limit.ip.apply-limit`).

#### Account deletion & retention

Two entry points, one cascade. `UserProfileService.deleteAccount(userId, password)` (`DELETE /api/auth/account`) is user-initiated and password-checked; `deleteInactiveAccount(userId)` is the retention sweep's system path and has no password because there is no session to prove one against. Both funnel into the same private helpers, so the cascade can never diverge between them — do not add a third path that reimplements it.

The cascade itself: own-schema rows (refresh/verification/reset tokens, then the user row) go synchronously, a `pending_user_deletions` marker is written **in the same transaction**, and the AMQP publish of `UserEvent.Deleted` is deferred to `AFTER_COMMIT` so it can never fire for a delete that rolled back. `PendingUserDeletionSweeper` re-publishes any marker the broker never confirmed. Downstream, `notification` drops `device_tokens` and `tabgroup` runs `removeUserFromAllGroups` (deleting groups that lose their last real member, cascading expenses/splits/history/activity) then `anonymizeOrDeleteParticipant` — the participant row is anonymized in place if surviving groups still reference it, so other members' balances stay correct.

`AccountRetentionSweeper` (`user/service/retention/`) deletes accounts dormant for `tabmates.account-retention.inactivity-threshold-days`, warning registered users `warning-lead-time-days` ahead via `UserEvent.InactivityWarning`. Both are config (defaults 730 and 30), so never restate them as fixed policy — the warning email carries the user's actual last-sign-in and deletion dates rather than "two years" for exactly that reason. Guests are deleted on the same clock but never warned — `users_anonymous` has no email column.

- **Eligibility is derived from `last_signed_in_at`, never scheduled.** Signing in bumps that column and the account simply stops matching; there is no pending state to unwind. `users_registered.deletion_warning_sent_at` exists *only* so the warning isn't re-sent daily through the grace period, and `RegisteredUserRepository.touchLastSignedInAt` clears it in the same UPDATE that records the sign-in. Do not add a deletion-schedule table — a stored deletion date drifts from config the moment the threshold is retuned.
- **One switch, defaulting off.** `tabmates.account-retention.enabled` (env: `TABMATES_ACCOUNT_RETENTION_ENABLED`, wired in `application-production.yml` like every other prod toggle) — so it flips per environment without rebuilding the image. There is no rehearsal mode: turning it on starts deleting on the next 03:30 tick. Eligibility is nothing but a predicate on `last_signed_in_at`, so size the candidate set with that query first.
- The sent-marker is written only after `EventPublisher.publish` returns `true`, so a broker outage retries rather than silently burning the one warning a user gets. Delivery past that point is still best-effort: `EmailService` swallows `MailException` and skips sends once `tabmates.email.quota` is exhausted, which is why `warning-batch-size` (50) sits well under the 500/day quota shared with all transactional mail. The warning query also skips unverified addresses — a bounced typo would burn quota silently.
- **The warning publish is the one sanctioned exception to the AFTER_COMMIT rule** in *Rules* below. That rule stops a rolled-back state change from being announced; this mail announces no change, it restates a predicate over already-committed data and stays true either way. Publish-then-mark trades a rare duplicate warning for never silently burning a user's only warning. Do not "fix" it to AFTER_COMMIT without also adding a durable marker + sweeper, as `UserDeletionCascadePublisher` has.
- Each account is its own transaction inside `AccountRetentionProcessor`, guarded by a per-user `pg_try_advisory_xact_lock`. The sweeper is deliberately **not** `@Transactional`: batch limits exist so no single run holds a transaction across hundreds of cascading deletes, and one failing account must not roll back the ones before it.
- **Candidate queries return ids, and the processor re-reads inside the lock.** The query commits before the batch drains, so a user who signs in mid-run would otherwise be judged on a stale `last_signed_in_at` and deleted by the very sweep that should have spared them. Never pass a candidate entity into the processor.
- **On first enable, accounts already past the deletion cutoff are deleted with no warning ever sent** — the warning window is `[deleteCutoff, warnCutoff)`, which they are already past, and nothing is scheduled ahead of time to catch them. Documented in `application-production.yml`; walk the threshold down in stages if that cohort must be warned.

### Group membership

Two ways out of a group, and they must stay distinct:

- `DELETE /api/group/{groupId}/leave` → `GroupService.removeParticipantFromGroup`. The user's own doing. Also the account-deletion cascade's entry point via `removeUserFromAllGroups`, so actor and target are always the same person. Writes `MEMBER_LEFT`/`LEFT`. Deletes the whole group when the last `REGISTERED`/`ANONYMOUS` member leaves (placeholders never keep a group alive).
- `DELETE /api/group/{groupId}/participants/{userId}` → `GroupService.removeParticipant`. Any member may remove any other member or placeholder. Writes `MEMBER_REMOVED`/`REMOVED` with the remover as actor. Rejects removing yourself (`CANNOT_REMOVE_SELF`, 400 — use leave) and the group creator (`CANNOT_REMOVE_GROUP_CREATOR`, 403). The creator can still leave voluntarily; they are only protected from *other* people.

Both load the group through `GroupRepository.findByIdForUpdate` (`PESSIMISTIC_WRITE`), and any new path that drops a membership must too. `GroupEntity` has no `@Version`, so without the row lock two removals of the same person — or a member removing someone who is leaving at that moment — both pass their checks against the same membership and both write, producing one departure recorded as `MEMBER_LEFT` *and* `MEMBER_REMOVED`, duplicate append-only activity rows, and notifications for a removal that happened once. `removeUserFromAllGroups` locks its groups in sorted id order so two concurrent account deletions cannot deadlock on a shared group.

Do not merge the two into one method with a flag. The feed distinguishes "left" from "was removed" and the second endpoint's guards would then apply to the deletion cascade, which must be able to remove anyone.

**Neither one deletes data.** Only the `group_participants_cross_ref` row goes; the `group_participants` row and every expense, split and history reference survive, so past balances still add up and the departed member's name still renders. This holds for placeholders too — removing one does *not* free its id. Erasure happens only via `GroupParticipantService.anonymizeOrDeleteParticipant` on account deletion, and full participant-row deletion only in `deleteGroupAndCleanup` (group death) or `PlaceholderClaimService` (a claim, which reassigns every reference first). There is no balance or settle-up guard on either path.

### Recurring entries

A **recurring series** is a stored template plus a repetition rule that `RecurrenceSweeper` (`tabgroup/service/recurrence/`) turns into ordinary `TabEntry` rows. All three entry types recur, `SETTLEMENT` included. Schedules are managed over REST (`RecurringSeriesController`); the entries they produce are written server-side and pushed over `/ws/group` like any other.

- **The server is the only writer of occurrences, and it is a sweep, not a client trigger.** Balances are shared, so a ledger that only advanced when someone opened the app would leave every other member's numbers stale. Clients cover the gap by rendering a due-but-unwritten occurrence as a placeholder — that, not the trigger, is what makes offline work.
- **`RecurrenceSweeper` pages until candidates run out**, up to a `MAX_PAGES_PER_RUN` ceiling of 1,000 pages that exists only to stop a runaway loop and logs a warning if it is ever reached. `batch-size` is a page size, not a cap on a run. Taking only the first page would re-sweep the same series every time and starve everything ordered behind it, because the candidate query has no least-recently-swept ordering. `cap-occurrences`/`cap-months` bound one *series* per run and only bite after a long stretch with the feature disabled.
- **The candidate scan is keyset-paged on `id`, never by offset.** Materializing a series can deactivate it, which drops it out of the candidate predicate mid-run; under offset paging the tail shifts up by however many the run just finished off and the next window steps over exactly that many live series. `findSweepCandidateIds` takes the last id of the previous page (`SWEEP_START_CURSOR`, all-zero, on the first call).
- **Nothing about a schedule reaches the broker.** Neither `TabEntryService.materializeOccurrence` nor any path in `RecurringSeriesService` calls `EventPublisher.publish` — the only route to the broker, and from there to FCM and the notification stream. Both still broadcast over `/ws/group` through in-process Spring events: generated entries as `NEW_TAB_ENTRY` (via `TabEntryMaterializedEvent`, which also lands in the activity feed), schedule changes as `RECURRING_SERIES_CHANGED` (via `RecurringSeriesChangedEvent`). So an open group screen updates live while nobody is woken at 04:15 about rent they knew was coming, or notified that someone moved next month's. This is where `/ws/group` and the notification stream deliberately diverge.
- **Every change to a schedule is broadcast to the whole group**, from `RecurringSeriesService` on create (the idempotent replay included, since that is exactly the frame a retrying client may have missed), "this and future", skip, unskip and end — but only where something actually changed; the no-op guards on those methods gate the publish too. The payload is the canonical `RecurringSeriesDto` and carries no `requestId`: schedules are managed over REST, so there is no socket request to answer. Without this frame a member's edit reaches everyone else only on their next `/api/sync`, which for a client holding a healthy socket means its next reconnect.
- **`(recurring_series_id, recurring_occurrence_date)` is unique and not filtered by `deleted_at`.** That pair is the slot, and it is what makes the sweep and a client promoting an offline placeholder converge on one row instead of racing to create two — a client sends slot coordinates and the server resolves them, so no id-derivation scheme has to be reimplemented per platform. Excluding soft-deleted rows would resurrect an entry a member deleted on purpose, on the next sweep.
- **`recurring_occurrence_date` is not `entry_date`.** A materialized occurrence is an ordinary entry whose date stays editable; the slot must not move with it, or the edit reopens it for regeneration.
- **Editing appends a revision, never mutates one.** "This and future" closes the current `recurring_rules` row (`until_date`) and inserts the next `sequence_no`; the series id never changes, so occurrences already written and dates already skipped survive. Materialization reads only the newest revision — backlog left on a superseded one is deliberately abandoned rather than replayed under a template the user has already replaced. `effectiveFrom` must be a date the current schedule actually produces, or the edit silently re-anchors the rhythm.
- **Every path that changes a series loads it through `RecurringSeriesRepository.findByIdForUpdate`**, the sweep included. All of them are read-then-write and `RecurringSeriesEntity` has no `@Version`, so without the row lock two "this and future" edits both read the newest `sequence_no` and both insert the next one — `uq_recurring_rules_series_sequence` rejects the second member's edit as a 500 — and a repair racing the sweep is left parked with a template that is no longer broken. The sweep's `pg_try_advisory_xact_lock` does not cover any of this; it only keeps two sweeps off one series. The idempotent create replay is the one unlocked read, because it mutates nothing.
- **A skipped occurrence still consumes its slot**, so skipping one of a twelve-occurrence schedule leaves eleven rather than running a month longer.
- **Skips ship back on `RecurringSeriesDto.skippedOccurrenceDates`, in full.** Every client renders a due-but-unwritten occurrence as a placeholder, so a skip it cannot see becomes a placeholder that never resolves — nothing is ever written for that slot, and it sits in the list and in everyone's balance indefinitely. Past dates are deliberately included: because a skipped slot is still consumed, a client that cannot see the old ones projects a `COUNT` series past its real end, and a pruned old skip is indistinguishable from a slot that never had one. Populated on every path that emits the DTO — `RecurringSeriesMappers.toRecurringSeries` takes it as a required argument with no default so a missed path is a compile error. Batch it (`findAllBySeriesIdIn`) wherever more than one series is being mapped; `SyncService` and `getSeriesForGroup` both do.
- **`needs_attention` means one thing: the template is broken and a human must fix it.** Set when the payer, receiver or a split participant is no longer a group member — leaving never deletes data, so a rule can outlive its people, and materializing then would break the same current-member invariant every hand-created entry is held to. Cleared only by a successful "this and future" edit. Hitting a run's cap sets nothing; the `materialized_slot_count` cursor alone resumes it.
- **Template validation reuses `TabEntryService.validateEntryText`/`validateSplitAmounts`** (both `internal` for this reason) so a schedule and a one-off entry cannot drift apart, including the rounding tolerance. `RecurringSeriesService` restates their `InvalidTabEntryException` as `InvalidRecurringRuleException` — shared rules, correct error code.
- **`max-active-series-per-user` (default 10)** caps active schedules per member across all their groups; a series is a standing instruction to write into other people's ledgers. Ending one frees its slot. Exceeding it is `409 TOO_MANY_ACTIVE_SERIES` with `limit` in the body — deliberately not the `400 INVALID_RECURRING_RULE` a bad template gets, because the two send a member to different screens (fix a field, versus end one of your existing schedules) and a single code forces a client to hedge between them.
- **FX goes through `ExchangeRateResolver`.** The currency API exposes latest rates only, so the only implementation ignores the date it is given — the parameter exists so a historical source is one new class and no call-site churn. It must never throw: it falls back to the template's rate so a sweep cannot fail on a third-party outage.
- **New participant-referencing tables must be added to three places.** `PlaceholderClaimService` (reassignment), and both `GroupParticipantRepository.isReferencedByAnyGroupData` and `findCleanupCandidateIdsForGroup`. All four recurring tables carry FKs to `group_participants`; missing any of them fails a placeholder claim or participant cleanup with a foreign-key violation.
- `tabmates.recurring-entries.enabled` ships **on** and is a kill switch, not a rollout gate. Off stops the sweep and returns `503 RECURRING_ENTRIES_DISABLED` from the schedule endpoints; entries already written are untouched. Turning it back on resumes from each cursor, so a disabled stretch is caught up rather than skipped.

### Client version gate
Every request to `/api/**` and `/ws/**` must declare its client version, enforced by `ClientVersionFilter` (`user/api/config/ClientVersionFilter.kt`). It is a servlet filter registered **before `ApiKeyFilter`** so a blocked client is answered by the gate rather than with `401` — `/api/auth/refresh` is not exempt, so that ordering is what keeps the update dialog reachable once a token expires. `ClientVersionGateOrderingTest` (`app`) assembles the real chain and asserts it; the unit test cannot, and a reordered `addFilterBefore` would otherwise regress silently.

- **Wire:** `X-Client-Version: <platform>/<major>.<minor>.<patch>` (`android`, `web`, `desktop`, `ios`). Native clients additionally send `X-Client-Token`. Browsers cannot set headers on a WebSocket handshake, so `/ws/group` and `/api/notifications/stream` also accept `client_version`/`client_token` query params (same fallback as `JwtAuthFilter`). `ios` is listed even though no iOS build ships yet: the client's `appUpdatePlatform` already returns it, and an unlisted platform fails `ClientVersion.parse` and is refused with `CLIENT_VERSION_INVALID`, which no config change can fix, whereas a listed-but-unconfigured one gives `CLIENT_PLATFORM_UNSUPPORTED`, which one does.
- **`426` means "updating fixes this", and nothing else does.** Only `CLIENT_VERSION_UNSUPPORTED` (below `min-supported`) gets it, with `{code, message, latestVersion, minSupportedVersion, updateUrl}` — field names deliberately identical to `AppVersionDto`, so a client binds one shape whether it asked or was told. Every other rejection is **`403`**:

  | code | status | cause | does updating help? |
  |---|---|---|---|
  | `CLIENT_VERSION_UNSUPPORTED` | `426` | build below the floor | yes |
  | `CLIENT_VERSION_MISSING` / `_INVALID` | `403` | pre-gate build, client bug, or a non-client caller | not claimed a version, so not below the floor |
  | `CLIENT_TOKEN_INVALID` | `403` | build-secret rotation or CI wiring broken | no — the new build ships the same broken token |
  | `CLIENT_PLATFORM_MISMATCH` | `403` | `Origin` absent or not allow-listed | no |
  | `CLIENT_PLATFORM_UNSUPPORTED` | `403` | no `update-urls` entry for the platform | no, but config fixes it |

  Answering the `403` rows with `426` would tell the entire user base to update and leave them exactly as blocked afterwards, with no self-service way out. Don't collapse them back together.

  The `403` bodies are not all the same, though. The bottom three know their platform and carry `{code, message}` only — an `updateUrl` there sends the user to download something that leaves them just as blocked. The top row does *not* know its platform (there is no header to read one from), and it is what every build shipped **before** the gate will hit, so it carries `{code, message, latestVersion, minSupportedVersion}` — both are global values — plus an `updateUrl` **only when the request `Origin` identifies a browser**, since `web` is then the one platform derivable without a declared one. See `ClientVersionFilter.unidentified`.
- **Below `latest`** → the request succeeds and carries `X-Client-Latest-Version`, emitted whether or not the gate is enforcing — it blocks nobody, and withholding it would make rollout step 1 the one phase where a client that is merely behind is told nothing. There is no "recommended" threshold — the server states that a newer release exists and the client owns the decision to prompt. That header must stay in the CORS `exposedHeaders`, or browsers hide it from JS and the whole thing silently does nothing on web.
- **Build token:** `base64url(HMAC-SHA256(secret, "<platform>|<major>.<minor>.<patch>"))`, minted by CI at build time and baked into the artifact, never in source. **That canonical string must match byte for byte in every client repo** — a mismatch locks out every native client at once, and only the Redis kill switch gets you back. The secret is the HMAC key as raw UTF-8, no base64 decoding. `tabmates.client-version.build-secrets` is a comma-separated accept-list, newest first: rotate by prepending, drop the old entry a release later.
- **The build secret is not `tabmates.api-key`, and must never be.** The API key is *a secret shipped inside the app* — same value every build, extractable from any APK. The build token is *a signature over the app's identity* — different per release, and the app holds only the token, never the key. If the API key were the HMAC key, anyone who unzipped a build could mint `android|9.9.9` and the gate would collapse to a plain header. What the token actually buys: a client on an old version cannot claim a newer one, because that token only exists once that version has been built.
- **Platform is bound to origin, but only against accidents.** A `web` claim requires a matching `Origin`, a native claim requires its absence. `Origin` is just a header, so a deliberate caller still sends `Origin: <our web origin>` + `X-Client-Version: web/9.9.9` and skips both the token and the API key. The binding catches misconfigured clients, not attackers — see *What this is not*.
- **Beware serving web from the same host as the API.** Browsers omit `Origin` on same-origin `GET`s, so every such request would read as native, fail the binding, and `403` with `CLIENT_PLATFORM_MISMATCH`. `ApiKeyFilter` already assumes web is cross-origin; this makes the assumption load-bearing in a second place.
- **`min-supported` is one global value and always manual.** The clients are one multiplatform monorepo with one `APP_VERSION` and one tag stream, so there is nothing per-platform about a version. From `tabmates.client-version.min-supported` (env `TABMATES_MIN_CLIENT`), overridable at runtime via Redis key `client_version:min-supported` holding a bare version string — no JSON, because this gets typed by hand under pressure. Unparseable values are ignored rather than applied; `DEL` reverts to config; changes apply within 15 s (`refreshFromRedis`). Only `tabmates.client-version.update-urls.<platform>` stays per platform, because a Play Store listing, a GitHub release page and the web app are different destinations; those carry real defaults in `application-production.yml` and normally need no env var. Startup fails if any platform lacks one while the gate is enabled.
- **`latest` is one global value and is learned, not configured.** The clients are one multiplatform monorepo (`TabMates/app`) with a single tag stream, so `GitHubReleaseFeedClient` polls `tabmates.client-version.release-feed.url` and takes the highest settled tag. It reads the **plain releases listing, not `/releases/latest`** — that endpoint 404s here because every release is flagged `prerelease`, and building on it would silently never resolve a version while looking healthy. Drafts and non-semver tags are skipped; a `v` prefix is stripped. A tag only counts once it is older than `settle-duration` (4 h), so Play Store review and staged rollout can catch up.
- **Safety invariant: nothing learned from the network may ever move `min-supported`.** A wrong `latest` costs a premature update prompt; if it could raise the hard floor it would 426 the entire user base at once. Keep the two paths separate.
- **`latest` is floored by `min-supported`** — `latest() = max(seed, learned, min-supported)`. The settle window routinely leaves the feed behind a just-raised floor, and advertising a `latest` below it would put a version in the `426` body that the same gate refuses: "update to 1.1.0" from a server that only accepts 1.2.0. This runs the *opposite* way to the invariant above — an operator-set floor informing an advisory value, never the network raising the floor — so do not "simplify" it away. The clamp is applied on read, not written into `client_version:latest`, so lowering the floor gives the feed's own answer back immediately.
- **Kill switch:** `redis-cli SET client_version:enabled false` turns the gate off within 15 s, and it is the **only** lever that reaches the `403` failures above — lowering `min-supported` does nothing about a bad build token, because the token check runs before the floor is consulted. Parsing is deliberately lopsided: an absent or affirmative value leaves config in charge, **any other value disables**, typos included. This key is only ever touched in a panic, so a fumble has to land on "off". `DEL` hands control back to `TABMATES_CLIENT_VERSION_ENABLED`.
- **Escape hatch:** the learned value is stored monotonically at Redis key `client_version:latest`. To advertise a release immediately instead of waiting out the settle delay, `redis-cli SET client_version:latest 0.0.30` — the poller only ever writes upwards, so it will not walk that back. Lowering after a rollback is likewise a manual `SET`, but only down to `max(tabmates.client-version.latest, min-supported)`, which `latest()` clamps to; keep that seed at its `0.0.0` default and the floor is the only bound left — the right one, since advertising below it would name a version the gate refuses.
- `ClientVersionPolicyStore` **fails open to config** on a Redis or feed outage — unlike the rate limiter, which fails closed, because failing closed here would 426 every client at once. The feed poll runs on every instance with no distributed lock; that is fine and intentional (idempotent, monotonic write, a couple of requests/hour against GitHub's 60/hour unauthenticated limit).
- **Exempt:** `/api/app-version`, and that is the whole list — everything outside `/api/**` and `/ws/**` (actuator, api-docs, swagger-ui) was never gated to begin with, so listing it implied a protection it never provided. `GET /api/app-version?platform=android` returns `{latestVersion, minSupportedVersion, updateUrl}` so a client can prompt proactively; it is unauthenticated, API-key-exempt and never version-gated, because a blocked client has to be able to read it. **The route and those field names are the client's, not ours:** `features/appupdate` in `TabMates/app` already calls this contract and derives forced/optional/up-to-date itself, and released builds already depend on it — renaming anything here breaks exactly the clients that can no longer be updated.
- **What this is not.** The version claim is self-reported and a rebuilt client can forge it; the token only raises the bar to "possess a real release artifact for the version you claim". **And that bar is one header high:** web carries no token by construction (a secret in a browser bundle is not secret), web is identified only by the spoofable `Origin`, so `curl -H 'Origin: <our web origin>' -H 'X-Client-Version: web/9.9.9'` skips the HMAC *and* the API key. The token is worth its keep against stale real clients, not against anyone who read this paragraph. **The durable enforcement for a breaking API change is removing the old endpoint** — do not treat this gate as a reason to keep serving an old contract.

**Rollout.** Fail-closed with no grace mode: a missing or unparseable header is a rejection, not a warning. But **every request is evaluated and counted even while the gate is off**, so step 1 produces evidence rather than hope:

1. Deploy with `TABMATES_CLIENT_VERSION_ENABLED=false`. Expose metrics (`TABMATES_ACTUATOR_ENDPOINTS=health,metrics`; default is `health` alone) and watch `tabmates.client_version.check`, tagged `outcome` / `platform` / `enforcing`. Anything but `outcome=pass` is a client that *would* be blocked. `/actuator/metrics/**` is `permitAll` in `SecurityConfig` and skipped by `ApiKeyFilter` — otherwise it answers `401` and this step cannot be run at all — so **exposure is the only thing keeping it closed. Keep actuator off the public internet.**
2. Ship clients that send the headers. Wait for the non-`pass` outcomes to drain.
3. Flip `TABMATES_CLIENT_VERSION_ENABLED=true`. If it misfires, `SET client_version:enabled false` — do not wait on a redeploy.

### WebSocket
Tab entry CRUD operations use raw WebSocket (not STOMP) via `TabGroupWebSocketHandler`. Messages use `IncomingWebSocketMessage`/`OutgoingWebSocketMessage` wrappers with a `type` enum discriminator and JSON `payload` string.

- **Incoming types** (`IncomingWebSocketMessageType`): `NEW_TAB_ENTRY`, `UPDATED_TAB_ENTRY`
- **Outgoing types** (`OutgoingWebSocketMessageType`): `NEW_TAB_ENTRY`, `UPDATED_TAB_ENTRY`, `TAB_ENTRY_DELETED`, `GROUP_METADATA_CHANGED`, `ACTIVITY_EVENT`, `REMOVED_FROM_GROUP`, `RECURRING_SERIES_CHANGED`, `ERROR`, `ACK`
- `REMOVED_FROM_GROUP` is the one membership frame that is **unicast, not broadcast**: `onLeftGroup` sends it to the removed user's own sessions when `GroupParticipantLeftEvent.removedByUserId` is set, before pruning them from the group's routing map. Remaining members get the usual `GROUP_METADATA_CHANGED`; the removed user cannot, because that broadcast no longer reaches them. A self-leave (`removedByUserId == null`) sends nothing extra — that user already knows.
- `ACTIVITY_EVENT` carries a single `ActivityEventDto` — the same shape `GET /api/activity` returns, so the client has one mapper for both. Published as a Spring `ApplicationEvent` from the write site and broadcast by a `@TransactionalEventListener(AFTER_COMMIT)`, like every other listener in the handler.
- `RECURRING_SERIES_CHANGED` carries a single `RecurringSeriesDto` — the same shape `/api/sync` and the REST endpoints return, so the client reuses one mapper. Never has a `requestId`, because schedules are managed over REST and no socket request asked for it, and it goes to the whole group including the member who made the change. See the recurring-entries section above for when it fires.
- Auth: JWT access token in `Authorization` header during the WebSocket handshake; token expiry is tracked per-session and enforced via scheduled pings.
- Per-session rate limiting (30 messages/minute) and ping/pong heartbeat (30 s interval, 60 s timeout) are built into the handler.
- Sessions are wrapped in `ConcurrentWebSocketSessionDecorator` at connect. Four thread pools send on them (the container thread, the scheduled pinger, the `AFTER_COMMIT` listeners, the ack) and `sendMessage` is not thread-safe. Don't store the raw session in `UserSession`.
  - **Never send on the session the container hands to `handleTextMessage` / `handleTransportError`** — that one is raw. Look up `sessions[session.id]` and send on `UserSession.session`. `handleTextMessage` resolves it before the size and rate-limit checks for exactly this reason, which also means a session that was never registered gets no reply at all.

#### Ack contract

**Every inbound envelope carries a required client-generated `requestId`**, and every write is answered on the originating session — `ACK` on success, `ERROR` with the same id on rejection. This is what lets a client hold a durable outbox row until the write is known to have landed; without it a socket that drops between commit and echo loses the write silently. There is deliberately **no protocol version field**: an envelope without a `requestId` fails to deserialize and is answered `INVALID_JSON`, so the floor is enforced by `min-supported` like every other breaking client change.

- **`ACK` payload is the canonical `TabEntryDto`** — the same shape the `NEW_TAB_ENTRY` broadcast carries, so the client reuses one mapper and a single frame both applies the server's ids and clears the pending write.
- **Ack is sent *after* the group broadcast**, and that order is load-bearing: the client drops its pending write on the ack, so the entity has to have reached it first. Per-session frame order is preserved.
- **The origin socket sees `ACTIVITY_EVENT` before either.** `recordEntryActivity` runs inside the service's transaction, so its `AFTER_COMMIT` listener fires during commit — i.e. before `addX`/`updateX` even returns to the handler. The full order on the writer's own socket is `ACTIVITY_EVENT` → `NEW_TAB_ENTRY`/`UPDATED_TAB_ENTRY` → `ACK`. Only the last of those is a completion signal; don't move activity broadcasting to the handler to "fix" the order.
- **Errors are correlated except the two raised before the envelope is parsed.** `MESSAGE_TOO_LARGE` and `RATE_LIMITED` carry no `requestId` and never will — they are backpressure on the session, not a verdict on any one write, and the client keeps every pending row and retries. Parsing before rate-limiting would hand a flooding session exactly the cost the limiter exists to bound.
- **`ErrorDto.retryable`** says whether re-sending could succeed, so the client doesn't hardcode our code list. `INTERNAL_ERROR`, `RATE_LIMITED` and `REQUEST_IN_FLIGHT` are `true`; every validation or authorization verdict (`INVALID_JSON`, `INVALID_TAB_ENTRY`, `TAB_ENTRY_NOT_FOUND`, `GROUP_NOT_FOUND`, `GROUP_PARTICIPANT_NOT_FOUND`, `GROUP_ACCESS_DENIED`, `MESSAGE_TOO_LARGE`) is `false`.
- **Retries are replay-safe.** `completedRequests` maps `(userId, requestId)` → the written entry's id for 10 min (capped at 2000, swept every 60 s) and re-acks a retry without re-writing or re-broadcasting. Creates are already idempotent on the entity id, but **updates are not** — `updateSplitEntry`/`updateSettlement` unconditionally write a history row, an append-only `group_activity` row the client can never be told to retract, and a push notification. A claim only becomes a replayable result once the write commits, so a failure stays retryable.
  - **`reserveRequest` claims the id atomically (`putIfAbsent`) before the service call, and that is load-bearing.** Read-then-write around the call leaves a window where two retries of one id both miss and both proceed — and they are not on one socket, so the container serialising a single session does not save you: a reconnect re-drains the outbox on a new session while the old session's frame is still in flight, on a different thread. Both proceeding means a duplicate `NEW_TAB_ENTRY` broadcast to every group member on a create, and an `OptimisticLockException` surfaced as a spurious `INTERNAL_ERROR` on an update. A record with a null `tabEntryId` is an in-flight claim; the loser is answered `REQUEST_IN_FLIGHT` (retryable) rather than left in silence.
  - **Every path out of a claimed request must `releaseRequest`** — the membership refusal, the null-id refusal, and the `catch (e: Throwable)` around the write. A leaked claim answers every retry `REQUEST_IN_FLIGHT` until the TTL expires it. In-flight claims are exempt from the sweep's capacity pass for the same reason: evicting one readmits the duplicate it exists to block.
  - It stores the **id, not the payload**: a replay re-reads via `TabEntryService.getTabEntry` so the ack reflects the entry's current state. A frozen copy would walk a retrying client's local row backwards past someone else's edit inside the TTL. If the entry is gone the record is dropped and the id re-claimed.
  - **A soft-deleted entry is replayed, not treated as gone.** `getTabEntry` includes soft-deleted rows deliberately: the ack's `TabEntryDto` carries `deletedAt`, the same signal the sync payload uses, so it agrees with the `TAB_ENTRY_DELETED` the client already got. Dropping the record instead sends the retry back through the write — and `addSplitEntry` returns the existing row for a duplicate id, so a create would re-broadcast `NEW_TAB_ENTRY` for a deleted entry to the whole group.
  - **`requestId` is validated before it is used as a key** — non-blank, ≤ 128 chars, else `INVALID_JSON`. Blank ids from one user all collide on one cache key, so the second write would be answered with the first one's ack and never happen; unbounded ones let a client pin `MAX_COMPLETED_REQUESTS` × their length in memory.
- **The null-id refusal comes before the membership check** in `handleUpdatedTabEntry`. It is the more specific verdict and it skips a DB query; authorizing first sends `GROUP_ACCESS_DENIED` *and* `INVALID_JSON` for one `requestId` when both are true.
  - `sweepCompletedRequests` takes **one** snapshot for both the expiry and capacity passes. Ranking a second, larger read against a stale count could evict a still-fresh entry, and that turns a retry that should have replayed into a duplicate write — silently. The `internal` overload taking `now`/`maxEntries` exists for the tests.
- **A write is never dropped in silence.** A group missing from the in-memory `userGroupIds` view is re-read from `GroupService` before it counts as a rejection (`canWriteToGroup`), and a real rejection gets `GROUP_ACCESS_DENIED`. The two bare `return`s this replaced are how writes vanished after a re-auth. `userGroupIds` is also dropped when a user's last session closes, so a reconnect rebuilds it instead of inheriting a view built at some earlier login.
  - `reloadGroupsForUser` is **additive and must stay that way.** The query runs outside `connectionLock` (it blocks), so its result can already be behind a concurrently committed `onJoinGroup`/`onGroupCreated`; replacing the set would evict that group and cut the user out of its broadcasts until their next write. Pruning is `onLeftGroup`'s job. A lingering entry grants nothing either way — `TabEntryService` re-checks the group against the writer on every call, so this map is routing, never authorization.

### User-facing links & deep links
Every link the server emits to a user is built against the **public web host** — `tabmates.public-base-url` (env: `TABMATES_PUBLIC_BASE_URL`, e.g. `https://app.tabmates.de`; dev default `http://localhost:8080/`), **decoupled from the API host**. When the app is installed, Android App Links open it; otherwise the web client at the same origin handles the URL. Tokens/ids are URL-encoded and links use `https` in prod.
- **Emails** (`notification/.../service/EmailService.kt`): verify → `{public}/verify/{token}`, reset → `{public}/reset-password/{token}`. These are **client** routes, not API paths — the link host is the public web host, the client opens the matching screen and calls the API endpoint (`GET /api/auth/verify`, `POST /api/auth/reset-password`) on the **API** host. All three verify flavors (account verification, guest→registered migration, email change) share the single `/verify` route, because all three redeem through the same endpoint.
- **Push / websocket deep links** (`notification/.../infra/deeplink/DeepLinkBuilder.kt`): `{public}/groups/<groupId>`, delivered in the FCM `data["deepLink"]` field and the websocket `NotificationEventDto.deepLink`.
- The same value is the trusted websocket allowed-origin in production. Invite/join links (`/j/<token>`) are built by the **client**, not the server — the backend only mints the raw invite token.

### Offline Sync
Offline-first clients sync via `GET /api/sync` (`tabgroup/.../api/controllers/SyncController.kt`, logic in `SyncService.kt`):
- No `since` param → full account-wide snapshot. `since=<Instant>` (the `serverTime` from the previous response) → incremental delta.
- The delta is driven by `updated_at` change cursors (e.g. `groups.updated_at` + index `idx_groups_updated_at`, added in `V12`). New tables/columns that participate in sync need the same cursor treatment.
- Deltas include soft-deleted tab entries (non-null `deletedAt`); `activeGroupIds` lets clients prune groups they lost access to.
- **Idempotent creates:** clients may supply the entity ID on create (`NewTabEntryDto.id: TabEntryId?` → optional `tabEntryId` params in `TabEntryService`). If the ID already exists, the create is a no-op returning the existing entity — the primary key doubles as the idempotency key (no separate header/table). Any new mutating endpoint reachable by offline clients must be replay-safe the same way (see `TabEntryCreateIdempotencyTest`).
- JSON responses ≥ 1 KB are gzip-compressed (`server.compression` in `application.yml`) — mainly for the initial sync snapshot.

### Activity feed
A second, separate sync surface: `GET /api/activity` (`tabgroup/.../api/controllers/ActivityController.kt`, logic in `GroupActivityService.kt`). Do not fold it into `/api/sync` — the two have different cursor semantics:
- `/api/sync` reconciles **current state** by id under last-write-wins, so its `updated_at` cursor may safely re-deliver a row.
- `/api/activity` streams **history** from the append-only `group_activity` table (added in `V18`). Every row must arrive exactly once and in order, so the cursor is `seq` (a `BIGSERIAL`), `since` is an **exclusive** lower bound (`seq > since`), and the client loops pages until `hasMore == false`. `limit` defaults to 200 and is clamped to 500.
- Scoped to the groups the user **currently** belongs to, and deliberately includes events that predate their join — a new member already sees every past expense and balance.
- `seq` is assigned at INSERT, not COMMIT, so `GroupActivityService.record` takes a global `pg_advisory_xact_lock` before inserting. Without it a concurrent commit can permanently hide a row from a polling client. Any new write site must go through `record` rather than saving the entity directly.
- `group_activity` deliberately has **no** foreign keys on `actor_user_id` / `target_user_id` / `tab_entry_id` (only `group_id`, which cascades). See `docs/migrations/V18__add_group_activity.md` for why, and for the two consequences: `PlaceholderClaimService` must remap ids on claim, and `GroupParticipantService.anonymizeOrDeleteParticipant` must scrub the denormalized `target_username` on account deletion.

## Build & Run

```bash
./gradlew build                                       # Full build + tests + ktlint check
./gradlew test                                        # Tests only
./gradlew :tabgroup:test                              # One module's tests
./gradlew :tabgroup:compileKotlin                     # Compile one module
./gradlew :app:bootRun --args='--spring.profiles.active=dev'  # Run with dev profile (relaxed rate limits, ddl-auto=update)
./gradlew ktlintCheck                                 # Lint only
./gradlew ktlintFormat                                # Auto-format
./gradlew clean build 2>&1 | bash .github/check-compiler-warnings.sh  # CI's warnings gate
```

### CI (`.github/workflows/pr-build.yml`)
PRs run two jobs: `ktlintCheck`, and `./gradlew build` (which includes the test suite) followed by a **compiler-warnings baseline gate**: `.github/check-compiler-warnings.sh` fails the build on any Kotlin `w:` warning not matched by a line in `.github/compiler-warnings-baseline.txt`. Fix new warnings; only append to the baseline if a warning is genuinely acceptable. Reproduce locally with `./gradlew clean build 2>&1 | bash .github/check-compiler-warnings.sh`.

Convention plugins in `build-logic/` apply shared config. New library modules should apply `tabmates.spring-boot-service`; only `app` applies `tabmates.spring-boot-app`. The version catalog is at `gradle/libs.versions.toml` — add dependencies there, not inline.

### Release (`.github/workflows/release-pipeline.yml`)
Pushing a `vX.Y.Z` tag builds the jar **on the runner**, packages it with `.github/docker/Dockerfile.release`, pushes the image under three tags, pins the Coolify application to the exact version via `PATCH /api/v1/applications/{uuid}`, deploys it, and polls `/api/v1/deployments/{uuid}` until the deployment reports `finished`.

| Tag | Moves | For |
| --- | --- | --- |
| `vX.Y.Z` | never | the only thing production is ever pinned to |
| `vX` | within the major | **the recommended default** — fixes arrive, breaking majors don't. `docker-compose.yml` uses it |
| `latest` | every release | newest release regardless of major |

The image is a **manifest list for `linux/amd64` and `linux/arm64`**. arm64 is what the production host runs; amd64 is for everything else that pulls it. One compile serves both — the jar is architecture-independent, so the second platform only re-packages it.

**Nothing deploys from the moving tags**, because the deploy job always pins Coolify to the exact version. Two consequences worth knowing: they follow whichever release was tagged most recently rather than the highest version (a hotfix cut from an older branch moves them backwards), and a `workflow_dispatch` redeploy does not move them at all, since that path skips the build job.

**There are two Dockerfiles, and they are not interchangeable:**

| File | Used by | Builds from |
| --- | --- | --- |
| `.github/docker/Dockerfile.dev` | dev environment, auto-deploys on every push to `main` | source, compiled on the host |
| `.github/docker/Dockerfile.release` | `release-pipeline.yml`, tags only | a jar built beforehand by the runner |

The release one compiles nothing on purpose: a Spring Boot jar is architecture-independent, so building it natively and emulating only the packaging keeps an arm64 release at minutes instead of the better part of an hour under QEMU. Building it by hand needs `./gradlew :app:bootJar -PAPP_VERSION=<v>` to have run first, plus the matching `--build-arg APP_VERSION=<v>`. Their runtime halves are duplicated deliberately — change one, change the other, or dev and production stop agreeing on how the server is run.

Both need `gradle.properties` in the build context, because the root build script resolves the version from the `APP_VERSION` property declared there. The context-wide ignore rules live in the repository-root `.dockerignore`; BuildKit only reads that path or `<dockerfile>.dockerignore`, so do not move it back beside the Dockerfiles. The production server only pulls — it no longer compiles anything. Redeploy or roll back by running the workflow manually **from an existing tag**; it refuses to run from a branch, skips the image build, and mints no second GitHub Release.

The version is not hardcoded: the root `build.gradle.kts` reads `-PAPP_VERSION`, which release CI supplies through the Dockerfile's `APP_VERSION` build arg, and `springBoot { buildInfo() }` bakes it into `META-INF/build-info.properties`. `gradle.properties` holds the local fallback. Never set the version directly in a build script.

**Rolling the image back does not roll the schema back.** Flyway is forward-only and migrates at boot, so a release containing a destructive migration is not rollback-safe — check that before tagging, not after.

### Required Infrastructure
PostgreSQL, Redis, RabbitMQ. `docker-compose.yml` at the repository root brings all three up together with the released server image from GHCR (amd64 + arm64); copy `.env.example` to `.env` first. `docker-compose.build.yml` is the override that runs the working tree instead, building it as `ghcr.io/tabmates/server:local` so it never shadows a released tag. Dev profile (`application-dev.yml`) uses `ddl-auto: update`; production uses `validate`. Each module uses its own **database schema** (e.g., `user_service`, `group_service`, `notification_service`) declared in `@Table` annotations — Flyway creates them from `spring.flyway.schemas`, so a fresh database needs no manual preparation.

**Flyway** is configured in `app/` and enabled only in the `production` profile. SQL scripts live in `app/src/main/resources/db/migration/` and follow the `V{n}__{description}.sql` naming convention. Each migration gets a companion doc in `docs/migrations/V{n}__{description}.md`.

**The migrations must build a database from empty.** So: a migration may only assume what earlier migrations created, never a table dev happens to have because `ddl-auto: update` created it there.

For the same reason `application-production.yml` sets **no** `baseline-on-migrate` / `baseline-version`. Those existed to skip the missing V1; with a complete migration set a baseline can only cause harm, stamping a non-empty schema as already migrated so V1 never runs and `validate` fails on the first missing table.

Dev runs no migrations, so SQL is still first executed in production. The guard before tagging is a compose run against an empty volume — the `production` profile, Flyway on, `ddl-auto: validate` on. It must be the **build override**, because plain `docker compose up` pulls a released tag and would only re-test an image that already shipped:

```bash
docker compose -f docker-compose.yml -f docker-compose.build.yml down -v
docker compose -f docker-compose.yml -f docker-compose.build.yml up --build
```

Follow it with a write (`POST /api/auth/register-anonymous`) — validation checks the shape of the schema, not that it accepts data. See `docs/migrations/V1__initial_schema.md`.

## Code Style
- **ktlint** with experimental rules enabled; runs automatically on build
- Kotlin compiler flags: `-Xjsr305=strict` (strict null-safety for Java interop)
- JVM target: 21

## Testing
- JUnit 5 + MockK unit tests in `{module}/src/test/kotlin/`; run with `./gradlew test` (also part of `./gradlew build` and CI).
- Tests cover `common` (e.g. `RabbitMqConfigTest`), `tabgroup` (e.g. `SyncServiceTest`, `TabEntryCreateIdempotencyTest`), `user` (filter/interceptor-level: `ApiKeyFilterTest`, `JwtAuthFilterTest`, `ClientVersionFilterTest`, `IpResolverTest`), `notification`, and `app` (`ClientVersionGateOrderingTest`).
- `app` tests exist only for what cannot be checked anywhere else — `ClientVersionGateOrderingTest` assembles the real `SecurityFilterChain` and pushes requests through it, because filter *order* is invisible to a unit test of any single filter. Keep logic tests in their own module.
- Filters and interceptors are tested without a Spring context: instantiate the class directly and drive it with `MockHttpServletRequest`/`MockHttpServletResponse`/`MockFilterChain` (see `ApiKeyFilterTest`, `ClientVersionFilterTest`).
- Shared test infrastructure (JUnit 5, MockK, Spring Test) comes from build-logic; module-specific test dependencies go in that module's `build.gradle.kts` (see `tabgroup/build.gradle.kts`: `testImplementation(libs.mockk.test)`).

## Adding a New Module

1. Create `{name}/src/main/kotlin/de/tabmates/server/{package}/` with the `api/ → service/ → domain/ → infra/` layout, and add the module to `settings.gradle.kts`.
2. Apply `tabmates.spring-boot-service` in its `build.gradle.kts`. Only `app` applies `tabmates.spring-boot-app`. Never configure Spring/Kotlin by hand.
3. Depend on `common` only — never on another feature module. Add `app`'s dependency on the new module so it is component-scanned.
4. Give the module its own database schema (`{name}_service`) and declare it in every `@Table`; ship the schema and its tables as a Flyway migration plus a companion doc (see the `new-migration` skill).
5. Cross-module reactions go through a RabbitMQ event in `common/domain/events/` (see the `new-event` skill), never a direct call.
6. Add tests in `{name}/src/test/kotlin/`; module-specific test dependencies go in that module's `build.gradle.kts`.
7. Run `./gradlew ktlintFormat` and `./gradlew build` before opening a PR.

## Rules

- **Keep this file updated.** Whenever the architecture, tech stack, or project structure changes — a new module, a new convention plugin, a swapped library, a changed layer rule, a new security surface — update `AGENTS.md` in the same change.
- Never let a feature module depend on another feature module; shared types go to `common/`, cross-module reactions go through RabbitMQ.
- Never let a JPA `@Entity` or a repository type escape `infra/database/`; map to the domain model at the boundary.
- Never put JPA annotations on a `domain/model/` class — domain models are pure Kotlin.
- Never use raw `UUID` where a domain typealias exists (`UserId`, `GroupId`, `TabEntryId`, …).
- Never use Jackson 2 core/databind (`com.fasterxml.jackson.databind`/`.core`); this project is on Jackson 3 (`tools.jackson.*`). Annotations stay `com.fasterxml.jackson.annotation.*`.
- Never hardcode a dependency version; everything goes through `gradle/libs.versions.toml`.
- Never edit or renumber an applied Flyway migration — checksums are validated in production.
- Never fire a side effect (event, push, broadcast, email) inside a transaction that may roll back; use `@TransactionalEventListener(AFTER_COMMIT)`.
- Never add a table referencing `group_participants` without also updating `PlaceholderClaimService` and both reference sweeps in `GroupParticipantRepository`; the miss surfaces as a foreign-key violation during a placeholder claim or a group deletion, not at compile time.
- Never let a `@Scheduled` method page only the first batch of an unbounded candidate set — everything ordered behind it is starved forever unless the query rotates. Page until the candidates run out, and treat the batch size as a page size.
- Never introduce a new compiler warning; CI diffs against `.github/compiler-warnings-baseline.txt`.
- Never commit a code-review report; they are throwaway artifacts under the gitignored `.claude/reviews/`.

## Agent Tooling Layout

This repo is set up for **Claude Code** and **opencode**. Both read the same skills and the same reviewer brief — opencode loads `.claude/skills/<name>/SKILL.md` for Claude Code compatibility, so the skills are written once.

```
.claude/
  skills/<name>/SKILL.md          # shared by both tools — new-event, new-migration, run-server, code-review
  skills/code-review/
    SKILL.md                      # orchestrator workflow
    reviewer-instructions.md      # canonical reviewer brief (single source of truth)
  reviews/                        # generated review reports (gitignored, one per run)
  agents/code-reviewer.md         # Claude Code subagent (thin wrapper)
.opencode/
  agents/code-reviewer.md         # opencode subagent (thin wrapper)
  commands/code-review.md         # opencode /code-review slash command
```

| | Claude Code | opencode |
|---|---|---|
| Skills | `.claude/skills/` (native) | `.claude/skills/` (compat loader) |
| Reviewer agent | `.claude/agents/code-reviewer.md` | `.opencode/agents/code-reviewer.md` |
| Run a review | `/code-review [base]` (skill) | `/code-review [base]` (command, `subtask: true`) |

The reviewer runs in a fresh context so the review is not biased by the conversation that produced the change. Its only write is one markdown report under `.claude/reviews/` — never edit code, never touch a migration file, never run Gradle or the server. Reports are gitignored throwaway artifacts, so there is nothing to strip before commit.

Never add a `.opencode/skills/` copy of an existing skill — it forks the source of truth. Add skills under `.claude/skills/` only.

