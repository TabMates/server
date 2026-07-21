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

## 📄 License

This project is licensed under the GNU General Public License v3.0 – see the [LICENSE](LICENSE) file for details.

## 🤝 Contributing

Contributions are welcome once the project reaches a stable release. Stay tuned for contribution guidelines.

---

<div align="center">

**Made with ❤️ for hassle-free expense sharing**

</div>
