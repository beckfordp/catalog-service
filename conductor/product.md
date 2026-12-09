# Product Guide — catalog-service

## Context
Part of the **Gluon** platform (v1) — a production-grade microservices
e-commerce platform built pure-FP-first in Scala 3 (Cats Effect / http4s).
See the cross-repo [Gluon Product Vision](../../../docs/product.md) (in the
`gluon/` monorepo root) for the full platform vision, naming scheme, and
goals. This document scopes that vision down to catalog-service's own slice.

## What this service does
catalog-service owns the **Catalog** domain entity — the browsable product
list customers shop from — for Gluon's user stories. It is the only service
permitted to read or write the `catalog` Postgres database
(one-db-per-service). Read-heavy by design: `GET /catalogs` (US-1.1, done
2026-10-02) is the browse/list endpoint; a Redis read-through cache sits in
front of it (US-1.2, done 2026-10-03), cache-aside, invalidated on every
write (ADM-14, 2026-12-09).

Generated via `pure-service-generator` (giter8 template over `purerest`),
field-spec applied from `gluon/specs/catalog.yaml`, then hand-extended per
`gluon/backlogs/catalog-service.md`.

## Domain model
- **Catalog** — `name` (String), `description` (String, the short card
  tagline), `priceCents` (Int), `sku` (String, create-only — accepted on
  `POST /catalogs`, omitted from `PATCH`/`PUT` bodies and never changed after
  creation, **unique**: a reused SKU → `409` `SkuAlreadyExists`, enforced by
  the `catalog_sku_key` index), `longDescription` (optional, uncapped — the
  storefront product overlay paragraph), `image` (optional `imageUrl` +
  `imageAlt` pair — Unsplash URLs for now; a DB check keeps them paired),
  plus `id`, `createdAt`, `updatedAt` (gluon ADM-12/14, 2026-12-09). Field
  rules (`domain.CatalogRules`): non-blank `name`/`sku`, `priceCents` ≥ 0,
  `imageUrl` absolute https ≤ 2048 chars with non-blank `imageAlt` ≤ 300
  chars, no `imageAlt` without `imageUrl`, else `400` (`InvalidCatalog`) on
  `POST`/`PATCH`/`PUT`. `PATCH` and `PUT` are both full replace: omitted
  optional fields are cleared.
- **Status** (gluon ADM-15, 2026-12-09) — `status` `active|retired`
  (`domain.CatalogStatus`, column with check `catalog_status_check`,
  default `active`). Products are retired, not deleted, so orders and carts
  keep resolving their SKUs: `POST` always creates `active`; `PATCH`/`PUT`
  take an optional `status`, where omitted means **unchanged** (the one
  exception to full replace, so a copy edit never un-retires); unknown value
  → `400`. `GET /catalogs/{id}` returns retired entries too. `DELETE` stays a
  hard delete for dev cleanup.
- **Operator token** (gluon ADM-16, 2026-12-09) — writes (`POST`, `PATCH`,
  `PUT`, `DELETE`) need `Authorization: Bearer <token>`, the ADR 0024 dev
  operator token (`operator-auth`, env `OPERATOR_TOKEN`, default
  `dev-operator-token`; dev gate, not production auth). Missing or wrong →
  `401 {"error": "Invalid operator token"}` before any validation; reads stay
  open; CORS allows `Authorization`; the token is never logged.
- **Admin search** (gluon ADM-18, 2026-12-09) — `GET /catalogs?q=` matches
  a case-insensitive substring of `name` or `sku` (literal `%`/`_`; trimmed,
  blank = none; over 100 chars → `400`), ANDed with `status` and paging;
  `X-Total-Count` counts matches. Searches bypass the list cache.
- **`GET /catalogs`** (US-1.1, done 2026-10-02) — browse/list endpoint.
  Optional `limit` (default 20, max 100) and `offset` (default 0) query
  params (`domain.Page`); results ordered newest-first (`created_at DESC`,
  ties broken by `id DESC` so pages are stable); plain JSON array
  response (no envelope) plus an `X-Total-Count` response header for the
  true total; invalid `limit`/`offset` → `400` (`InvalidPagination`).
  Optional `status` filter `active` (default — the storefront view),
  `retired` or `all`; page and `X-Total-Count` follow it; unknown → `400`
  (`InvalidStatusFilter`) (ADM-15). Items
  are card summaries (`CatalogSummaryResponse`: no `longDescription`, which
  only `GET /catalogs/{id}` returns). No
  filtering/sorting beyond newest-first, no cursor-based pagination — both
  explicitly deferred.
- **Redis read-through cache** (US-1.2, done 2026-10-03) — `CatalogListCache`
  sits in front of `GET /catalogs`'s store lookup, cache-aside. Keyed by the
  status filter (ADM-15) and the exact `(limit, offset)` pagination pair
  requested (each distinct page is
  cached independently); cached value is the page plus its total count, so a
  hit still returns a correct `X-Total-Count` without touching the store.
  Keys also carry a generation (`catalog-list:gen`); every successful
  create/update/delete `INCR`s it, so all cached pages miss at once and old
  entries age out via the TTL (60s default). A miss carries the generation
  read before the store query, so a write racing a read can't leave a stale
  page behind (ADM-14, 2026-12-09 — replaces the original TTL-only
  freshness). A failed invalidation is logged, never fails the write. A Redis
  read error falls back to Postgres (uncached) and a write error is logged;
  neither fails the request (TD-16.4).

## User stories in scope (gluon/docs/user-stories.md)
- US-1.1 — browse/list catalog endpoints (done 2026-10-02)
- US-1.2 — Redis read-through cache (done 2026-10-03)
- gluon ADM-12/14 — product copy/media fields, unique SKU, write-invalidated
  list cache (2026-12-09, track `catalog-copy-media_20261209`)
- gluon ADM-13 — demo seed carries copy + media (2026-12-09, track
  `seed-copy-media_20261209`): `scripts/watches.json` is the single source
  for the 100-watch catalogue (tagline, `longDescription`, Unsplash
  `imageUrl`/`imageAlt`, 60 illustrative photos round-robin);
  `seed-watches.sh` creates missing SKUs and backfills only absent
  copy/media on existing ones, so operator edits survive reruns
- gluon ADM-15 — retire instead of hard delete: `status` field, list
  `status` filter (2026-12-09, track `catalog-retire_20261209`)

## Sequencing (gluon/PLAN.md)
- **Phase 6 — Catalog** *(independent of the fulfillment spine — can run
  anytime)*: US-1.1, then US-1.2 — both done, closing Phase 6. No external
  service dependencies — only this repo's own Postgres/Redis.
- Exit criteria (per PLAN.md): list/get endpoints tested, cache-hit vs.
  cache-miss path both covered — met.

## Events
- Publishes: none
- Consumes: none

## Out of scope for this service
- Auth/identity (no user-service yet)
- Cart/checkout (cart-service's job)
- Order/payment data (order-service/payment-service's job) — other services
  never read this service's database directly; any reference to catalog
  data elsewhere (e.g. order-service's `order_items`) is a logical reference
  + snapshot only, never a live lookup or FK
