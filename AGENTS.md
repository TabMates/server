# AGENTS.md

## Project Overview

TabMates Server is a **Kotlin/Spring Boot 4** monorepo backend for collaborative expense splitting. It uses a **multi-module Gradle build** where each module is an in-process library (not a separate microservice), but modules communicate asynchronously via **RabbitMQ** for cross-cutting concerns.

## Module Architecture

```
app/          → Spring Boot entry point, security config, application YAML profiles
common/       → Shared types, events, JWT service, RabbitMQ config, exception handling
user/         → Auth (register/login), JWT filter, rate limiting, email verification
tabgroup/     → Groups, expenses (TabEntry), splits, WebSocket real-time updates
notification/ → Email sending via Thymeleaf templates, listens to user events
build-logic/  → Gradle convention plugins (tabmates.kotlin-common, tabmates.spring-boot-service, tabmates.spring-boot-app)
```

**Dependency flow:** `app` depends on all modules; `user`, `tabgroup`, `notification` depend on `common`. Feature modules never depend on each other — they communicate via RabbitMQ events defined in `common/`.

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

### WebSocket
Tab entry CRUD operations use raw WebSocket (not STOMP) via `TabGroupWebSocketHandler`. Messages use `IncomingWebSocketMessage`/`OutgoingWebSocketMessage` wrappers with a `type` enum discriminator and JSON `payload` string.

## Build & Run

```bash
./gradlew build                                       # Full build + ktlint check
./gradlew :app:bootRun --args='--spring.profiles.active=dev'  # Run with dev profile (relaxed rate limits, ddl-auto=update)
./gradlew ktlintCheck                                 # Lint only
./gradlew ktlintFormat                                # Auto-format
```

Convention plugins in `build-logic/` apply shared config. New library modules should apply `tabmates.spring-boot-service`; only `app` applies `tabmates.spring-boot-app`. The version catalog is at `gradle/libs.versions.toml` — add dependencies there, not inline.

### Required Infrastructure
PostgreSQL, Redis, RabbitMQ. Dev profile (`application-dev.yml`) uses `ddl-auto: update`; production uses `validate`. Each module uses its own **database schema** (e.g., `user_service`, `group_service`) declared in `@Table` annotations.

## Code Style
- **ktlint** with experimental rules enabled; runs automatically on build
- Kotlin compiler flags: `-Xjsr305=strict` (strict null-safety for Java interop)
- JVM target: 21
- No tests exist yet — test infrastructure (JUnit 5, MockK, Spring Test) is configured in build-logic

