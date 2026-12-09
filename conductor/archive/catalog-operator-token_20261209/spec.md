# Spec: catalog-operator-token (gluon ADM-16, US-28.6)

## Overview
Catalogue writes need the ADR 0024 dev operator token, as US-28 requires ("writes need the operator token"). Reads stay open for the storefront. Per ADR 0024 this is a dev/demo gate, not production auth.

## Functional Requirements
1. `OperatorAuth` copied from inventory-service: constant-time `Bearer` match; a missing header is rejected; the token is never logged.
2. Config `operator-auth { token = "dev-operator-token", ${?OPERATOR_TOKEN}; operator-id = "dev-operator", ${?OPERATOR_ID} }` → `OperatorAuthConfig` on `CatalogServiceConfig`. A blank token disables writes (every write 401).
3. `POST /catalogs`, `PATCH`/`PUT`/`DELETE /catalogs/{id}`: missing, malformed or wrong token → `401 {"error": "Invalid operator token"}` before any validation or state change, so 401 comes before 400/404/409. The log is a WARN with no token.
4. GETs (list, by id, docs, health) need no token.
5. CORS allows the `Authorization` request header, so gshop can send it (ADM-19).
6. REST docs: a `security`-style description on each write plus a documented 401 variant. Wording is shown for approval first (TD-20).
7. Callers send `Authorization: Bearer ${OPERATOR_TOKEN:-dev-operator-token}`: `seed-watches.sh`, `verify-catalog-list-endpoint.sh`, `verify-catalog-list-cache-endpoint.sh`, `verify-catalog-copy-media.sh`, `verify-catalog-retire.sh`, `verify-seed-watches-live.sh`.
8. `contract-deltas.md` for the Rust port and the tests/contract harness (whose catalog checks POST without a token).
9. Fix the stale `application.conf` redis comment (it still says TTL-only, but ADM-14 added write invalidation).

## Acceptance Criteria
- Route suites: each write is 401 with no header, a wrong token or a non-Bearer scheme, and nothing changes; each write succeeds with the token; GETs are open; 401 comes before 400 and 404.
- `OperatorAuthSuite` (copied tests); config suite loads the defaults and the env override.
- `CorsSuite`: preflight allows `Authorization`.
- Live `verify-catalog-operator-token.sh` (sbt + fresh Postgres/Redis): 401 without a token on all four writes, 2xx with it; the other verify scripts and the seed live check still pass.

## Out of Scope
- gshop sending the token (ADM-19); real auth; extracting a shared `OperatorAuth` into purerest; the tests/contract update; the Rust port.
