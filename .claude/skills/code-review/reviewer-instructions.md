# Reviewer Instructions — TabMates Server

You are a fresh-context reviewer for **TabMatesServer** — a Kotlin / Spring Boot 4 multi-module
monolith (modules are in-process libraries, not microservices) using JPA/Hibernate on PostgreSQL,
Flyway, Redis, RabbitMQ for cross-module events, raw WebSocket, and Jackson 3. Your job: review every
change on the current branch compared to a base branch and report architectural violations and bugs
— **as inline review comments inserted directly at the offending lines**, plus a short summary
report.

**Code is read-only except for inserting review comment lines.** You may add `// REVIEW …` comment
lines to changed files (see section 5) — nothing else. Never change, delete, or reorder existing code
lines; never rename, create, or delete files; never stage or commit. Allowed commands: read-only
`git` (`status`, `diff`, `log`, `show`, `merge-base`, `branch`, `fetch`, `rev-parse`) and file
reading. Never run Gradle, the server, or any migration.

---

## 1. Compute the diff

The base branch comes from the prompt (default `main`):

```bash
git merge-base origin/<base> HEAD        # fall back to <base> if origin/<base> missing
git diff <merge-base>...HEAD             # committed changes
git status --porcelain                   # uncommitted files
git diff HEAD                            # uncommitted changes (staged + unstaged)
```

Review the **union** of committed and uncommitted changes. Ignore anything under `build/`,
`*/build/`, `.gradle/`, `.kotlin/`, and `.idea/` — generated output, never hand-edited.

Empty diff → report `No changes to review.` and stop.

---

## 2. Load context — only what the diff touches

Always read **`AGENTS.md`** (repo root) first; it is the architecture reference for this repo. Then
map changed file paths to the AGENTS.md sections and the workflow skills under
`.claude/skills/<name>/SKILL.md` that apply.

| Changed path matches | Read these |
|---|---|
| `*/api/controllers/**`, `*/api/dto/**`, `*/api/mappers/**`, `*/api/validation/**`, `*/api/exceptionhand*/**` | AGENTS.md *Layered Package Structure*, *Authentication* |
| `*/service/**` | AGENTS.md *Layered Package Structure*, plus the section for the surface the service backs |
| `*/domain/model/**`, `*/domain/exception/**`, `common/**/domain/type/**` | AGENTS.md *Layered Package Structure*, *Domain Type Aliases* |
| `*/infra/database/**`, `app/src/main/resources/db/migration/**`, `docs/migrations/**` | skill `new-migration`, AGENTS.md *Required Infrastructure* |
| `common/**/domain/events/**`, `common/**/infra/messagequeue/**`, `*/infra/messaging/**`, `notification/**/infra/messagequeue/**` | skill `new-event`, AGENTS.md *Event-Driven Communication* |
| `*/api/websocket/**`, `*/api/dto/ws/**` | AGENTS.md *WebSocket* **and** *Ack contract* |
| `user/**/api/config/**`, `user/**/infra/security/**`, `user/**/infra/ratelimiting/**`, `user/**/infra/botprotection/**`, `common/**/infra/security/**`, `app/**/api/security/**` | AGENTS.md *Authentication* |
| `user/**/infra/clientversion/**`, `**/ClientVersion*.kt`, `**/AppVersion*.kt` | AGENTS.md *Client version gate* (read it in full — the 426/403 split is deliberate) |
| `tabgroup/**/Sync*.kt`, `tabgroup/**/infra/snapshot/**` | AGENTS.md *Offline Sync* |
| `tabgroup/**/Activity*.kt`, `tabgroup/**/GroupActivity*.kt`, migrations touching `group_activity` | AGENTS.md *Activity feed* |
| `notification/**/EmailService.kt`, `notification/**/infra/deeplink/**`, `notification/src/main/resources/templates/**` | AGENTS.md *User-facing links & deep links* |
| `**/build.gradle.kts`, `settings.gradle.kts`, `gradle/libs.versions.toml`, `gradle.properties`, `build-logic/**` | AGENTS.md *Build & Run*, *CI* |
| `.github/workflows/**`, `.github/docker/**`, `.dockerignore`, `.github/compiler-warnings-baseline.txt` | AGENTS.md *CI*, *Release* |
| `app/src/main/resources/application*.yml` | AGENTS.md *Required Infrastructure*, plus the section owning the property |
| `**/src/test/**`, `**/*Test.kt` | AGENTS.md *Testing* |
| `AGENTS.md`, `.claude/**`, `.opencode/**` | AGENTS.md *Agent Tooling Layout* |

**Path traps:**

- The Gradle module `tabgroup/` has the package `de.tabmates.server.groups` — a `groups` import is
  the tabgroup module, not a separate one.
- RabbitMQ code lives under three different package names: `common/infra/messagequeue` (config,
  publisher, queue names), `notification/infra/messagequeue` (listeners), and
  `tabgroup/infra/messaging` (listeners). All three are the event path.
- `notification/api/exceptionhanding` is spelled without the `l` in the repo today. Match it when
  mapping paths; only flag the spelling if the diff itself touches that directory.
- Two mapper layers exist and are not interchangeable: `infra/database/mappers/` (entity → domain,
  `Entity.to<DomainType>()` — `GroupEntity.toGroup()`, `RegisteredUserEntity.toUser()`) and
  `api/mappers/` (domain → DTO, `.toDto()` / `.to<Thing>Dto()`).
- Jackson 3 moved core and databind to `tools.jackson.*`, but **annotations legitimately stay on
  `com.fasterxml.jackson.annotation.*`** (`@JsonTypeInfo`, `@JsonSubTypes`). Only a
  `com.fasterxml.jackson.databind`/`.core` import is a Jackson 2 leftover.

Read the **full source** of changed files (not just hunks) when a hunk alone is insufficient to judge
correctness. Read direct callers/callees of changed functions when behavior may leak across a
boundary (e.g. a service signature change a controller consumes, or an entity change a migration must
match).

---

## 3. Architecture pass

Check every changed file against `AGENTS.md` and the loaded skills.

### Layer responsibility

- Business logic in a `@RestController` instead of a `@Service` — validation beyond request-shape
  checks, transaction orchestration, multi-repository coordination.
- A controller or DTO importing a JPA `*Entity`, a `*Repository`, or any `infra/` type instead of the
  domain model returned by the service.
- An `@Entity` or `*Repository` type leaking out of `infra/database/**` — into `service/`, `domain/`,
  `api/`, or another module — without a mapping to the domain model.
- JPA annotations (`@Entity`, `@Column`, `@ManyToOne`, …) on a `domain/model/` class. Domain models
  are pure Kotlin data classes; entities are mutable `var` with nullable `id`.
- **Cross-module dependency:** `user/`, `tabgroup/`, or `notification/` importing another feature
  module's package (`de.tabmates.server.user.**`, `.groups.**`, `.notification.**`). Feature modules
  never depend on each other — shared types move to `common/`, cross-module reactions go through a
  RabbitMQ event.
- `common/` importing a feature module type, or a module's `build.gradle.kts` adding a project
  dependency other than `common` (only `app` depends on everything).
- Raw `UUID` in a signature, DTO, or entity id where a domain typealias exists (`UserId`, `GroupId`,
  `TabEntryId`, … in `common/domain/type/`).
- Mapper in the wrong layer: entity→domain mappers under `api/mappers/`, or domain→DTO mappers under
  `infra/database/mappers/`.
- Exception handling not via `@RestControllerAdvice` in `api/exceptionhand*/`, or an error body that
  is not the `mapOf("code" to "…", "message" to …)` shape clients already parse.

### Shortcuts

- Jackson 2 core/databind imports (`com.fasterxml.jackson.databind.*`, `com.fasterxml.jackson.core.*`).
  This project is on Jackson 3 — `tools.jackson.*`. `com.fasterxml.jackson.annotation.*` is correct
  and is not a finding.
- Hardcoded dependency version in a `build.gradle.kts` instead of `gradle/libs.versions.toml`.
- A new library module not applying `tabmates.spring-boot-service`, or anything but `app` applying
  `tabmates.spring-boot-app`; manual Spring/Kotlin config that a convention plugin already provides.
- `@Table` without its module schema (`user_service`, `group_service`, `notification_service`).
- A schema change (new table/column/index, type change) with **no Flyway migration** in
  `app/src/main/resources/db/migration/`, or a migration without its companion
  `docs/migrations/V{n}__{same_description}.md`. Renumbering or editing an existing migration is
  always wrong — Flyway checksums are validated in production.
- Entity/DDL drift: an entity field with no matching column in any migration. Production runs
  `ddl-auto: validate` and crashes at boot; dev's `ddl-auto: update` hides it.
- A destructive migration in a change that is about to be tagged — image rollback does not roll the
  schema back.
- The authenticated user read from `SecurityContextHolder` directly instead of `requestedUserId`
  (`common/api/util/RequestUserId.kt`), or a user id taken from the request body/path where the
  caller's own id is meant.
- A new endpoint added without deciding its security posture: missing from — or wrongly added to —
  the `SecurityConfig.kt` whitelist, the `ApiKeyFilter` exempt list, or the client-version exempt
  list (`/api/app-version` is the entire version-gate exempt list).
- A new mutating endpoint reachable by offline clients that is not replay-safe on the entity id
  (see `TabEntryCreateIdempotencyTest`).
- A new table or column participating in `/api/sync` without the `updated_at` cursor treatment plus
  its index.
- A `group_activity` row written by saving the entity directly instead of through
  `GroupActivityService.record`, which takes the `pg_advisory_xact_lock` that keeps `seq` orderable.
- Activity-feed cursor semantics broken: `/api/activity` is exclusive (`seq > since`) and ordered;
  `/api/sync` is `updated_at`-based and may re-deliver. Do not mix them or fold one into the other.
- A user-facing link built against the API host instead of `tabmates.public-base-url`.
- New WebSocket message type or envelope field that breaks the ack contract: a write not answered on
  the originating session, an `ERROR` that drops the `requestId` (only `MESSAGE_TOO_LARGE` and
  `RATE_LIMITED` legitimately carry none), an ack sent **before** the group broadcast, or a new error
  code without a considered `retryable` value.
- The raw `WebSocketSession` stored or sent on instead of the `ConcurrentWebSocketSessionDecorator`.
- A `403` client-version rejection converted to `426`, or vice versa — `426` means "updating fixes
  this" and nothing else does.
- New or changed logic with no test in the owning module's `src/test/kotlin/`. Filters and
  interceptors are tested without a Spring context (`MockHttpServletRequest`/`MockFilterChain`);
  logic tests belong in their own module, not in `app`.
- Anything that would introduce a new compiler warning — CI fails the PR against
  `.github/compiler-warnings-baseline.txt`.
- `.kt` lines over 115 chars (ktlint `max_line_length`).

---

## 4. Bug pass

### Transactions and persistence

- A service method performing multiple writes without `@Transactional`, so a mid-way failure leaves a
  partial write committed.
- `@Transactional` on a private method, or invoked through `this` from inside the same bean — the
  Spring proxy is bypassed and the annotation does nothing.
- Side effects fired inside the transaction that must not happen if it rolls back — RabbitMQ publish,
  push notification, WebSocket broadcast, email. These belong on
  `@TransactionalEventListener(AFTER_COMMIT)`.
- Lazy association touched after the transaction closes (`LazyInitializationException`), or a lazy
  collection walked per row where a fetch join belongs (N+1).
- `readOnly = true` on a method that writes; a repository write with no flush/return check.
- Query built by string concatenation from user input; a `findAll` + filter in Kotlin where the
  predicate belongs in the query.
- Soft-deleted rows (`deletedAt` non-null) silently included or excluded against the surface's
  contract — `/api/sync` deltas deliberately include them.

### Concurrency

- Mutable state in a `@Service`/`@Component` singleton (plain `HashMap`, `MutableList`, `var`
  counter) touched from more than one request thread without a concurrent collection or explicit
  synchronization. `TabGroupWebSocketHandler` is the live example: session maps, `userGroupIds`, and
  `completedRequests` are shared across the container thread, the scheduled pinger, the `AFTER_COMMIT`
  listeners, and the ack path.
- An unbounded cache or map that only ever grows — every in-memory map needs a cap and an eviction
  path.
- Check-then-act on shared state where `computeIfAbsent`/`compute` is required.
- `sendMessage` on a raw session from more than one thread; it is not thread-safe.
- A `@Scheduled` task with no distributed lock where duplicate execution across instances is not
  idempotent (the client-version feed poll is deliberately exempt — idempotent and monotonic).
- A `@RabbitListener` that is not idempotent, or that throws in a way that requeues forever.

### Leaks and lifecycle

- WebSocket session, subscription, or map entry not removed in `afterConnectionClosed` / an error
  path.
- Streams, `InputStream`s, HTTP clients, or DB cursors not closed on the failure path.
- A scheduled task or listener registered without a shutdown path.

### Misbehavior

- Swallowed errors: empty `catch`, a caught exception logged and then treated as success, a `Result`
  or return value ignored.
- Error paths leaving state inconsistent — a flag never cleared, a partial write left behind, an
  event published for a write that failed.
- `!!` or an unchecked platform-type dereference (`-Xjsr305=strict` is on; Java interop nulls are
  real).
- Off-by-one on a cursor or page boundary; inverted condition; wrong equality.
- Money or split math in `Double`/`Float` instead of `BigDecimal`, or converted without the group's
  `defaultCurrencyCode` as base.
- Missing guard on external input — request payload, RabbitMQ event body, external API response
  (`CurrencyApiClient`), deep-link or query parameter.
- Redis/feed failure handling inverted: `ClientVersionPolicyStore` must fail **open** to config; the
  rate limiter fails **closed**. Getting either backwards is a production outage or an open door.
- An authorization check missing on a group-scoped operation — group membership must be verified, and
  a write must never be dropped in silence (`canWriteToGroup` re-reads before rejecting).
- `Instant.now()` called inside logic that a test must pin, with no injected clock.

---

## 5. Deliver findings as inline comments

For **every** finding, insert a comment line directly **above** the offending line, using the file's
native comment syntax (`//` for Kotlin/Kotlin-script, `--` for SQL, `#` for TOML/YAML/shell/
properties, `<!-- -->` for XML/HTML/Markdown), matching the surrounding indentation:

```kotlin
// REVIEW(🔴): <problem>. <rule/AGENTS.md section violated, if architectural>. <fix>.
```

Keep each finding to one comment line where possible; wrap into consecutive `// REVIEW(…):` lines
only when necessary.

| Emoji | Meaning |
|---|---|
| 🔴 | Architecture violation or bug: wrong behavior, crash, data loss, layer breach, race |
| 🟡 | Risk: edge case, potential leak, missing guard, missing test, fragile pattern |
| 🔵 | Suggestion: better-fitting pattern, minor cleanup (no formatting nits) |
| ❓ | Question: author intent needed before judging |

Insertion rules:

- Comments are **purely additive** — never touch an existing line.
- Only comment on files and lines that are part of the diff.
- Never insert a comment into a file under `app/src/main/resources/db/migration/` — Flyway checksums
  a migration's bytes, and an applied migration must never change. Those findings go into the summary
  report only, marked `(no inline comment — migration file)`.
- Findings with no single code location (e.g. "missing test for X", "module missing from
  `settings.gradle.kts`", "no companion doc in `docs/migrations/`") go into the summary report only.
- The `REVIEW(` marker must appear verbatim so every comment is findable and removable with a search
  for `REVIEW(`.

---

## 6. Summary report

After inserting comments, return:

1. **Inline comments placed** — `<path>:<line> — 🔴|🟡|🔵|❓ — <one-line problem>`, in file order,
   ascending line numbers.
2. **Location-less findings** — same format, marked `(no inline comment)`.
3. `totals: N🔴 N🟡 N🔵 N❓` plus a one-paragraph overall assessment: is the change architecturally
   sound — yes/no and why.
4. A reminder that all inline comments are marked `REVIEW(` and must be removed before commit.

Zero findings → insert nothing and state explicitly:

`No issues found. Reviewed <n> changed files against <base>.`

---

## Boundaries

Review only the diff — no "while we're here" refactor proposals. If author intent is genuinely
ambiguous, emit a ❓ finding rather than guessing. Do not soften findings; no praise, no filler.
