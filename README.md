<div align="center">

# TabMates Server

**The backend service for TabMates – a collaborative expense splitting application**

[![Kotlin](https://img.shields.io/badge/Kotlin-2.3-blue.svg?style=flat&logo=kotlin)](https://kotlinlang.org)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.0-brightgreen.svg?style=flat&logo=springboot)](https://spring.io/projects/spring-boot)
[![License](https://img.shields.io/badge/License-GPL--3.0-blue.svg)](LICENSE)

🚧 **Work in Progress** – This project is actively under development and will be released at a later date.

</div>

---

## 📖 About

TabMates Server is the backend API powering the TabMates application. TabMates helps friends, roommates, and travel companions effortlessly split shared expenses. Whether you're on vacation, living in a shared flat, or organizing any group activity with shared costs, TabMates keeps track of who paid what and calculates fair settlements.

## ✨ Features

- **👥 User Management** – Register with email or anonymously, with the option to later migrate an anonymous account to a full registered account
- **🔑 Authentication** – JWT-based auth with access & refresh tokens, email verification, and password reset flows
- **📊 Expense Groups** – Create and manage groups with multiple participants
- **💸 Flexible Expense Splitting** – Split costs equally, by exact amounts, percentages, or custom shares
- **⚡ Real-time Updates** – WebSocket support for instant synchronization across devices
- **🔔 Notifications** – Push notifications to notify you about new updates in a group
- **🔐 Security** – JWT-based authentication, rate limiting, and secure password handling

## 🏗️ Architecture

The project follows a **modular architecture** with clear separation of concerns:

```
TabMatesServer/
├── app/               # Main Spring Boot application entry point
├── common/            # Shared utilities, DTOs, and domain types
├── user/              # User authentication and account management
├── tabgroup/          # Group and expense management logic
├── notification/      # Email and push notification services
└── build-logic/       # Gradle convention plugins
```

**Dependency flow:** `app` depends on all modules; `user`, `tabgroup`, and `notification` depend on `common`. Feature modules never depend on each other — they communicate via RabbitMQ events defined in `common/`.

Each module follows a layered architecture:
- **API** – REST controllers, DTOs, and WebSocket handlers
- **Service** – Business logic and orchestration
- **Domain** – Core entities and domain events
- **Infrastructure** – Database repositories and external integrations

## 🛠️ Tech Stack

| Category | Technologies |
|----------|------------|
| **Language** | Kotlin |
| **Framework** | Spring Boot |
| **Database** | PostgreSQL, Redis (caching & sessions) |
| **Messaging** | RabbitMQ |
| **Authentication** | JWT (jjwt), API key filter |
| **Notifications** | Firebase Admin SDK, Spring Mail |
| **Real-time** | WebSocket |
| **Build** | Gradle with Kotlin DSL, Version Catalog |
| **Code Quality** | ktlint |

## 🚀 Getting Started

### Prerequisites

- JDK 21+
- PostgreSQL
- Redis
- RabbitMQ
- Firebase project (for push notifications)

### Configuration

The application requires the following environment variables:

```bash
# Database
POSTGRES_URL=jdbc:postgresql://localhost:5432/tabmates
POSTGRES_PASSWORD=your_password

# Redis
REDIS_HOST=localhost
REDIS_PORT=6379
REDIS_PASSWORD=your_redis_password

# RabbitMQ
RABBITMQ_HOST=localhost
RABBITMQ_PORT=5672
RABBITMQ_USERNAME=guest
RABBITMQ_PASSWORD=guest

# JWT
TABMATES_JWT_SECRET=your_secret_key

# Email (SMTP)
SMTP_HOST=smtp.example.com
SMTP_USERNAME=your_smtp_username
SMTP_PASSWORD=your_smtp_password

# Application
TABMATES_API_KEY=your_api_key
TABMATES_PUBLIC_BASE_URL=https://your-app-url.com

# Client version gate – blocks out-of-date clients with 426 so they can prompt to update.
# These three are the whole setup; everything else below has a working default.
# Deploy with ENABLED=false first, ship clients that send the headers, then flip it.
TABMATES_CLIENT_VERSION_ENABLED=false

# HMAC key for the per-release build token. Generate with `openssl rand -hex 32`. This is a
# CI secret, NOT the API key: the API key is shipped inside the app and extractable, so using
# it here would let anyone who unzips a build mint a token for any version. The app only ever
# holds the token its CI minted for it. Comma-separated accept-list, newest first – rotate by
# prepending, ship a release, then drop the old entry.
TABMATES_CLIENT_BUILD_SECRETS=current_secret,previous_secret

# The hard floor, one global value – the clients are one monorepo with one version stream.
# Always manual; it is the only value here that can block a user. Raising it blocks everyone
# below it at once. No-redeploy path: redis-cli SET client_version:min-supported 0.0.19
TABMATES_MIN_CLIENT=0.0.0

# If the gate misfires, this is the way out – it takes effect within 15s and, unlike the floor,
# it also stops the token/platform/missing-header rejections:
#   redis-cli SET client_version:enabled false     # DEL hands control back to the env var above
#
# Rollout is measurable, not hopeful: every request is evaluated and counted even while the gate
# is off. Expose metrics (actuator must not be public) and watch who *would* be blocked:
#   TABMATES_ACTUATOR_ENDPOINTS=health,metrics
#   curl localhost:8080/actuator/metrics/tabmates.client_version.check

# The advertised latest version is learned from the client monorepo's release tags, so it
# needs no upkeep. A tag only counts once it is 24h old, giving Play Store review and staged
# rollout time to catch up. To advertise sooner: redis-cli SET client_version:latest 0.0.30
TABMATES_LATEST_CLIENT=0.0.0            # seed/floor only; normally superseded by the feed
TABMATES_RELEASE_FEED_ENABLED=true
TABMATES_RELEASE_FEED_URL=https://api.github.com/repos/TabMates/app/releases
TABMATES_RELEASE_FEED_TOKEN=            # optional; only buys rate-limit headroom
TABMATES_RELEASE_SETTLE=24h
TABMATES_RELEASE_POLL=30m

# Where a blocked client is sent. Not a version, so still per platform – but these default to
# the real destinations in application-production.yml and normally need no override.
# TABMATES_UPDATE_URL_ANDROID / _WEB / _DESKTOP / _IOS

# Currency exchange (https://currencyapi.com) – used by the daily refresh of
# currency definitions and exchange rates served from /api/currencies
CURRENCY_EXCHANGE_API_KEY=your_currencyapi_com_key

# Firebase Admin SDK – Base64-encoded service-account key JSON
# (leave unset in local dev; see "Firebase Credentials" section below)
FIREBASE_CREDENTIALS_JSON=your_base64_encoded_firebase_json
```

#### Firebase Credentials

The app uses the **Firebase Admin SDK** for push notifications. The credentials are supplied differently depending on the environment:

| Environment    | How to provide credentials |
|----------------|---------------------------|
| **Local dev**  | Place the service-account JSON file at `app/src/main/resources/firebase-credentials/tabmates-firebase-adminsdk.json` (gitignored). Leave `FIREBASE_CREDENTIALS_JSON` unset; the app falls back to the classpath file automatically. |
| **Deployment** | Base64-encode the JSON file and set the result as `FIREBASE_CREDENTIALS_JSON`. The value contains only alphanumeric characters, so it is safe to store in `.env` files without quoting or escaping. |

**Encoding the credentials:**
```bash
base64 -w 0 tabmates-firebase-adminsdk.json
```
Copy the single-line output and paste it as the value of `FIREBASE_CREDENTIALS_JSON` in your deployment environment. No quotes are needed.

Download the key from **Firebase Console → Project Settings → Service Accounts → Generate new private key**.

### Running Locally

```bash
# Clone the repository
git clone https://github.com/your-username/TabMatesServer.git
cd TabMatesServer

# Build the project
./gradlew build

# Run with dev profile
./gradlew :app:bootRun --args='--spring.profiles.active=dev'
```

> **Dev profile defaults:** API key is `dev-api-key`, JWT expiry is 1000 minutes, and the WebSocket allowed origin is `http://localhost:8080`.

### Running Tests

```bash
./gradlew test
```

### Code Quality

```bash
./gradlew ktlintCheck    # Lint check
./gradlew ktlintFormat   # Auto-format
```

## 📦 Releasing

Production runs on [Coolify](https://coolify.io) and pulls a prebuilt image — it never compiles the project itself. Which instance and which application it deploys to is configured entirely through repository secrets, so no deployment target is named in this repository. Releases are cut by tag:

```bash
git tag v1.0.0 && git push origin v1.0.0
```

That triggers `.github/workflows/release-pipeline.yml`, which builds the jar, packages it with `.github/docker/Dockerfile.release` into `ghcr.io/tabmates/server:v1.0.0` (arm64, matching the production host), pins the Coolify application to that exact tag, deploys it, and fails the run if the deployment does not reach `finished`. The **dev** environment is untouched by this: it keeps auto-deploying every push to `main`, compiling from source with `.github/docker/Dockerfile.dev`. Only `vX.Y.Z` tags are accepted; anything else is rejected before an image is built. The tag is also the version the server reports — it flows through `-PAPP_VERSION` into `META-INF/build-info.properties`.

**Rollback / redeploy:** Actions → *Release Pipeline* → *Run workflow* → **Use workflow from:** the tag you want back. No image is rebuilt and no second GitHub Release is created — the run re-points Coolify at that tag and redeploys it. Running it from a branch is rejected.

> ⚠️ **Flyway is forward-only and migrates at boot.** Rolling the image back to an earlier tag does **not** roll the database schema back. A release containing a destructive migration is not rollback-safe — verify that before tagging.

### One-time setup

| Where | What |
| --- | --- |
| Coolify host | `docker login ghcr.io -u <user> -p <PAT>` with a `read:packages` PAT. The GHCR package is private; without this the first deploy fails on `docker pull` with a bare 401. |
| Coolify | The application must be of type **Docker Image** (`ghcr.io/tabmates/server`, port `8080`, health check `/actuator/health/liveness`). A git-based application cannot be converted to one — it has to be recreated, with the env vars copied over. |
| Coolify | API token with **`write` + `deploy`** permissions — both, and nothing more. `deploy` alone 403s on the `PATCH` that pins the image tag; `write` alone cannot trigger the deployment. Do not grant `root` (it can enable/disable the API itself) or `read:sensitive` (it exposes every application's env vars, which is where this project's secrets live). |
| GitHub secrets | `COOLIFY_URL` (instance origin, no trailing slash and no `/api/v1`), `COOLIFY_APP_UUID` (from the application's URL in Coolify), `COOLIFY_TOKEN`. The workflow fails immediately if any is missing. The GHCR push and the Release both use the built-in `GITHUB_TOKEN`. |

## 📄 License

This project is licensed under the GNU General Public License v3.0 – see the [LICENSE](LICENSE) file for details.

## 🤝 Contributing

Contributions are welcome once the project reaches a stable release. Stay tuned for contribution guidelines.

---

<div align="center">

**Made with ❤️ for hassle-free expense sharing**

</div>
