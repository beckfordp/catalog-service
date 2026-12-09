# Spec: catalog-retire (gluon ADM-15)

## Overview
Operators retire products rather than delete them. Retired products leave the storefront list but stay readable by id, so past orders and carts keep resolving their SKUs.

## Functional Requirements
1. Migration V4: `status TEXT NOT NULL DEFAULT 'active'` with check `status IN ('active','retired')`; existing rows become active. Index on `(status, created_at DESC, id DESC)` for the filtered list.
2. Domain: `CatalogStatus` enum (Active, Retired) on `Catalog`; wire values `active`/`retired`.
3. `POST /catalogs`: always creates `active`; no status field on create.
4. `PATCH`/`PUT /catalogs/{id}`: optional `status`. Omitted means unchanged, a documented exception to full replace, so a copy edit never un-retires. Unknown value → 400 `InvalidCatalog` (`status must be one of active, retired`).
5. `GET /catalogs`: optional `status` query param `active|retired|all`, default `active`; invalid → 400. Page, ordering and `X-Total-Count` follow the filter.
6. Redis list cache key includes the status filter; any write still bumps the generation.
7. `CatalogResponse` and `CatalogSummaryResponse` include `status`.
8. `GET /catalogs/{id}` returns retired products (with status).
9. `DELETE` stays a hard delete (dev cleanup), with its docs noting operators should retire instead.
10. REST docs (descriptions and examples) for every new field and param. Rust deltas go in the track's `contract-deltas.md`.

## Non-Functional
- TDD; coverage over 80% for new code; scalafmt; no change to metrics names.

## Acceptance Criteria
- Store, route and cache suites cover: default list hides retired; `status=retired` and `status=all`; totals per filter; PATCH retire then restore; PATCH without status keeps retired; invalid status 400s (body and query); GET by id of retired → 200 with status.
- Live `scripts/verify-catalog-retire.sh` (sbt + fresh Postgres/Redis): retire hides from the default list immediately (warm cache), restore brings it back, filters and totals correct.
- gluon contract tests (`tests/contract`) still pass unchanged.

## Out of Scope
- gshop UI (ADM-19); operator token on writes (ADM-16); search `q` (ADM-18).
- Cart/order validation against retired SKUs.
- Rust port implementation.
