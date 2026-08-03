---
name: run-server
description: >
  Run TabMates Server locally with the dev profile and verify it works. Use when asked to
  run/start the app, smoke-test a change against the live server, or hit an endpoint.
  Triggers: "run the server", "start the app", "bootRun", "test the endpoint locally".
---

# Run TabMates Server Locally

## Prerequisites
PostgreSQL, Redis, and RabbitMQ must be running.

Fastest: `docker compose up -d postgres redis rabbitmq` (root `docker-compose.yml`, needs `.env` —
copy `.env.example`). Naming the three services matters: dropping them also starts the `app`
service, which pulls the released GHCR image and runs the `production` profile — a different thing
from what this skill does. See below.

Or start them by hand:

```bash
podman run -d --name tm-postgres -e POSTGRES_PASSWORD=postgres -p 5432:5432 postgres:18-alpine
podman run -d --name tm-redis -p 6379:6379 redis:8-alpine redis-server --requirepass redis
podman run -d --name tm-rabbit -p 5672:5672 rabbitmq:4-alpine
```

## Required environment variables
`application.yml` has no defaults for infrastructure even in dev — export before running:

```bash
export POSTGRES_URL=jdbc:postgresql://localhost:5432/postgres POSTGRES_PASSWORD=postgres
export REDIS_HOST=localhost REDIS_PORT=6379 REDIS_PASSWORD=redis
export RABBITMQ_HOST=localhost RABBITMQ_PORT=5672 RABBITMQ_USERNAME=guest RABBITMQ_PASSWORD=guest
export TABMATES_JWT_SECRET=$(openssl rand -base64 32)   # must be Base64, or boot fails
export SMTP_HOST=localhost SMTP_USERNAME=dev@example.com SMTP_PASSWORD=x   # mail sending will fail, app still boots
export CURRENCY_EXCHANGE_API_KEY=dummy
```

Firebase: place the service-account JSON at `app/src/main/resources/firebase-credentials/tabmates-firebase-adminsdk.json` (gitignored) or leave `FIREBASE_CREDENTIALS_JSON` unset and expect push notifications to be unavailable.

## Run

```bash
./gradlew :app:bootRun --args='--spring.profiles.active=dev'
```

Dev profile: `ddl-auto: update` (schema auto-created, Flyway off), API key `dev-api-key`, IP rate limiting off, JWT expiry 1000 min, WebSocket origin `http://localhost:8080`.

Because Flyway is off here, **this run proves nothing about the migrations**. To exercise those:

```bash
docker compose -f docker-compose.yml -f docker-compose.build.yml down -v
docker compose -f docker-compose.yml -f docker-compose.build.yml up --build
```

Production profile, empty database, Flyway on, `ddl-auto: validate` on, built from the working tree.

## Verify

```bash
curl -s http://localhost:8080/actuator/health          # no API key needed → {"status":"UP"}
curl -s -H 'x-api-key: dev-api-key' http://localhost:8080/api/...   # all other endpoints need the header
```

Most `/api/**` endpoints additionally need a JWT: register via `POST /api/auth/register-anonymous` (with `x-api-key`) and use the returned access token as `Authorization: Bearer <token>`.
