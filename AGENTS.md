# AGENTS.md

## Project Overview

TabMates Server is a **Kotlin/Spring Boot 4** monorepo backend for collaborative expense splitting. It uses a **multi-module Gradle build** where each module is an in-process library (not a separate microservice), but modules communicate asynchronously via **RabbitMQ** for cross-cutting concerns.

## Module Architecture

```
app/          → Spring Boot entry point, security config, application YAML profiles, Flyway migrations (app/src/main/resources/db/migration/)
common/       → Shared types, events, JWT service, RabbitMQ config, exception handling
user/         → Auth (register/login/anonymous), JWT filter, API key filter, rate limiting, email verification, password reset, user profile (change username/password)
tabgroup/     → Groups (with title+description), expenses (TabEntry with history), splits, WebSocket real-time updates
notification/ → Email sending via Thymeleaf templates + push notifications via Firebase (FCM); listens to user events AND tabgroup events; device token management
build-logic/  → Gradle convention plugins (tabmates.kotlin-common, tabmates.spring-boot-service, tabmates.spring-boot-app)
```

**Dependency flow:** `app` depends on all modules; `user`, `tabgroup`, `notification` depend on `common`. Feature modules never depend on each other — they communicate via RabbitMQ events defined in `common/`.

> **Note:** Jackson 3 is in use (`tools.jackson.*` imports), not Jackson 2 (`com.fasterxml.jackson`).

## Key Conventions

### Layered Package Structure (per module)
Each feature module follows `api/ → service/ → domain/ → infra/`:
- **`api/controllers/`** – REST controllers (`@RestController`), DTOs in `api/dto/`, mappers in `api/mappers/`
- **`api/exceptionhandling/`** – `@RestControllerAdvice` returning `mapOf("code" to "...", "message" to ...)` format
- **`service/`** – Business logic with `@Service`, `@Transactional`
- **`domain/model/`** – Pure Kotlin data classes (no JPA annotations)
- **`domain/exception/`** – Domain-specific exceptions
- **`infra/database/entities/`** – JPA `@Entity` classes (mutable `var` properties, nullable `id`)
- **`infra/database/mappers/`** – Extension functions `Entity.toDomainModel()`
- **`infra/database/repositories/`** – Spring Data JPA repositories
- **Other `infra/` sub-packages as needed** – `infra/messaging/` (RabbitMQ listeners), `infra/api/` (external HTTP clients, e.g. `CurrencyApiClient`), `infra/snapshot/`, `infra/converters/`, `infra/config/`; request validation lives in `api/validation/`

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

### Authentication
JWT-based stateless auth. The authenticated user's ID is accessed via `requestedUserId` (a top-level `val` from `common/api/util/RequestUserId.kt` that reads `SecurityContextHolder`). Public endpoints are whitelisted in `app/.../SecurityConfig.kt`.

Client-tiered gate, enforced by `ApiKeyFilter` (`user/api/config/ApiKeyFilter.kt`):
- **Native clients** must include an `x-api-key` header (except `/actuator/health`, `/v3/api-docs`, `/swagger-ui`, `/api/auth/verify`). The key is configured via `tabmates.api-key` (env: `TABMATES_API_KEY`; dev default: `"dev-api-key"`).
- **Browser (web) clients** from an allowed origin skip the key entirely — a static key is not secret in a browser bundle. The signal is a request `Origin` that matches `tabmates.cors.allowed-origins` (env: `TABMATES_CORS_ALLOWED_ORIGINS`), checked via `AllowedWebOrigins` (`user/api/config/AllowedWebOrigins.kt`); the same helper backs CORS. `Origin` is a browser-vs-native heuristic, not a hard boundary.

Abuse-prone unauthenticated endpoints (`register`, `register-anonymous`, `login`, `forgot-password`) carry `@TurnstileProtected`: browser requests must pass a Cloudflare Turnstile challenge (token in the `cf-turnstile-response` header, verified server-side; `tabmates.turnstile.*`, env `TABMATES_TURNSTILE_ENABLED`/`TABMATES_TURNSTILE_SECRET`). Native clients (no web `Origin`) are exempt — they are gated by the API key. IP/email rate limiting (`@IpRateLimit`, `EmailRateLimiter`, Redis-backed) is on in production (`tabmates.rate-limit.ip.apply-limit`).

### WebSocket
Tab entry CRUD operations use raw WebSocket (not STOMP) via `TabGroupWebSocketHandler`. Messages use `IncomingWebSocketMessage`/`OutgoingWebSocketMessage` wrappers with a `type` enum discriminator and JSON `payload` string.

- **Incoming types** (`IncomingWebSocketMessageType`): `NEW_TAB_ENTRY`, `UPDATED_TAB_ENTRY`
- **Outgoing types** (`OutgoingWebSocketMessageType`): `NEW_TAB_ENTRY`, `UPDATED_TAB_ENTRY`, `TAB_ENTRY_DELETED`, `GROUP_METADATA_CHANGED`, `ACTIVITY_EVENT`, `ERROR`
- `ACTIVITY_EVENT` carries a single `ActivityEventDto` — the same shape `GET /api/activity` returns, so the client has one mapper for both. Published as a Spring `ApplicationEvent` from the write site and broadcast by a `@TransactionalEventListener(AFTER_COMMIT)`, like every other listener in the handler.
- Auth: JWT access token in `Authorization` header during the WebSocket handshake; token expiry is tracked per-session and enforced via scheduled pings.
- Per-session rate limiting (30 messages/minute) and ping/pong heartbeat (30 s interval, 60 s timeout) are built into the handler.

### User-facing links & deep links
Every link the server emits to a user is built against the **public web host** — `tabmates.public-base-url` (env: `TABMATES_PUBLIC_BASE_URL`, e.g. `https://app.tabmates.de`; dev default `http://localhost:8080/`), **decoupled from the API host**. When the app is installed, Android App Links open it; otherwise the web client at the same origin handles the URL. Tokens/ids are URL-encoded and links use `https` in prod.
- **Emails** (`notification/.../service/EmailService.kt`): verify → `{public}/api/auth/verify?token=…`, reset → `{public}/api/auth/reset-password?token=…`. The link host is the public web host; the client opens the screen and calls the API endpoint (`GET /api/auth/verify`, `POST /api/auth/reset-password`) on the **API** host — those endpoints are unchanged.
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
./gradlew :app:bootRun --args='--spring.profiles.active=dev'  # Run with dev profile (relaxed rate limits, ddl-auto=update)
./gradlew ktlintCheck                                 # Lint only
./gradlew ktlintFormat                                # Auto-format
```

### CI (`.github/workflows/pr-build.yml`)
PRs run two jobs: `ktlintCheck`, and `./gradlew build` (which includes the test suite) followed by a **compiler-warnings baseline gate**: `.github/check-compiler-warnings.sh` fails the build on any Kotlin `w:` warning not matched by a line in `.github/compiler-warnings-baseline.txt`. Fix new warnings; only append to the baseline if a warning is genuinely acceptable. Reproduce locally with `./gradlew clean build 2>&1 | bash .github/check-compiler-warnings.sh`.

Convention plugins in `build-logic/` apply shared config. New library modules should apply `tabmates.spring-boot-service`; only `app` applies `tabmates.spring-boot-app`. The version catalog is at `gradle/libs.versions.toml` — add dependencies there, not inline.

### Release (`.github/workflows/release-pipeline.yml`)
Pushing a `vX.Y.Z` tag builds the jar **on the runner**, packages it with `.github/docker/Dockerfile.release`, pushes `ghcr.io/tabmates/server:vX.Y.Z`, pins the Coolify application to that exact tag via `PATCH /api/v1/applications/{uuid}`, deploys it, and polls `/api/v1/deployments/{uuid}` until the deployment reports `finished`. The image is **arm64 only** — that is what the production host runs, and nothing else pulls it.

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
PostgreSQL, Redis, RabbitMQ. Dev profile (`application-dev.yml`) uses `ddl-auto: update`; production uses `validate`. Each module uses its own **database schema** (e.g., `user_service`, `group_service`, `notification_service`) declared in `@Table` annotations.

**Flyway** is configured in `app/` and enabled only in the `production` profile. SQL scripts live in `app/src/main/resources/db/migration/` and follow the `V{n}__{description}.sql` naming convention. Each migration gets a companion doc in `docs/migrations/V{n}__{description}.md` (docs currently exist for V3–V6; V7–V12 backfill is pending — don't let new migrations add to that gap).

## Code Style
- **ktlint** with experimental rules enabled; runs automatically on build
- Kotlin compiler flags: `-Xjsr305=strict` (strict null-safety for Java interop)
- JVM target: 21

## Testing
- JUnit 5 + MockK unit tests in `{module}/src/test/kotlin/`; run with `./gradlew test` (also part of `./gradlew build` and CI).
- Tests currently cover `common` (e.g. `RabbitMqConfigTest`) and `tabgroup` (e.g. `SyncServiceTest`, `TabEntryCreateIdempotencyTest`); `user`, `notification`, and `app` have none yet — add tests alongside new logic there.
- Shared test infrastructure (JUnit 5, MockK, Spring Test) comes from build-logic; module-specific test dependencies go in that module's `build.gradle.kts` (see `tabgroup/build.gradle.kts`: `testImplementation(libs.mockk.test)`).

