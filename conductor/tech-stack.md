# Tech Stack — catalog-service

## Language / runtime
- Scala 3.9.0
- JDK 21

## Effects / HTTP
- Cats Effect 3.7.0
- http4s 0.23.37 (ember-server)
- circe 0.14.16
- CORS — `org.http4s.server.middleware.CORS` (ships in `http4s-server`, no new
  dependency) wraps every response (`Cors.scala`). Allow all origins, methods
  limited to this service's five CRUD routes, `Content-Type` header allowed,
  credentials disallowed. Ported from `pure-service-generator`'s
  `cors_20261010` track (TD-1.2).

## API layer
- tapir 1.11.25 — route definitions and generated Swagger/OpenAPI docs
  (`purerest.docs.Docs`), served at `/docs`, kept in sync by construction.
  Every endpoint, parameter, DTO field and error is described with examples
  (purerest README "Documenting endpoints", gluon TD-20); `CatalogDocsSuite`
  asserts `Docs.undocumented` is empty

## Persistence
- skunk 1.0.0 — pure-FP, non-blocking Postgres access (runtime queries)
- Flyway 11.8.2 (+ flyway-database-postgresql) — schema migrations on startup
- postgresql JDBC 42.7.13 — Flyway-only (runtime scope), never used directly
  in application code

## Caching
- redis4cats-effects + redis4cats-log4cats 2.0.6 — cats-effect-native Redis
  client (US-1.2), caches `GET /catalogs` pages (`CatalogListCache`),
  cache-aside, keyed by a generation plus the exact `(limit, offset)`
  pagination params, 60s default TTL; every write bumps the generation
  (ADM-14, 2026-12-09 — was TTL-only). No Kafka — system-design.md marks this
  service's Kafka column "—"; it neither publishes nor consumes events.

## Config
- pureconfig 0.17.10 — typed config from `application.conf`

## Shared platform library
- `purerestlib` 0.7.3 (`io.github.beckfordp`) — tracing, structured logging,
  metrics, resilience (retry + circuit breaker), tapir-based docs (incl.
  `Docs.undocumented`, the REST docs coverage check — gluon TD-20.7). Consumed
  as a published GitHub Packages artifact, never vendored/`.dependsOn`.

## Testing
- munit 1.3.6 + munit-cats-effect 2.2.1
- log4cats-testing 2.8.0 — assert on structured log output
- testcontainers-scala 0.43.6 (postgresql + redis + munit modules) — real,
  ephemeral Postgres/Redis for integration tests, no manual local setup
- scalafmt (default Scala 3 style) — `sbt scalafmtCheck test` run in CI

## Packaging / local deploy
- sbt-native-packager (`JavaAppPackaging`, `DockerPlugin`)
- Docker image: `eclipse-temurin:21-jre`
- Docker Compose — local Postgres + Redis

## Target infrastructure (platform-wide, from `gluon/docs/system-design.md`)
- Local: OrbStack Kubernetes (see ADR 0002)
- Promotion: dev → staging → prod, all on AWS EKS, single AWS account /
  multi-namespace (see ADR 0004)
- CI/CD: GitHub Actions, candidate release = container image tag promoted
  through environments with automated smoke-test gates
