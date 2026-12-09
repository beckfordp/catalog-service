# Plan: catalog-retire_20261209

## Phase 1: Status in domain and store [checkpoint: 0c675ad]
- [x] Task: Migration V4 + domain cfb3b00
  - [x] Red: MigrationsSuite (column, default, check, index); CatalogStatus codec/parse tests
  - [x] Green: `V4__catalog_status.sql`; `domain.CatalogStatus`; `Catalog.status`
- [x] Task: Store status filter and update 8a28518
  - [x] Red: CatalogStoreSuite + CatalogStorePostgresSuite: list by Active/Retired/All with totals and ordering; update with Some(status) sets it, None keeps it; create is active
  - [x] Green: `CatalogStore.list(filter, limit, offset)`, `update(..., status: Option[CatalogStatus])`, in-memory + Postgres
- [x] Task: Conductor - User Manual Verification 'Status in domain and store' (Protocol in workflow.md)

## Phase 2: REST and cache [checkpoint: 2aa99de]
- [x] Task: REST descriptions/examples → user approval (TD-20 rule) (approved 2026-12-09)
- [x] Task: Cache key includes filter b35874a
  - [x] Red: CatalogListCacheSuite (+ metered/fallback): pages cached per filter; invalidate clears all
  - [x] Green: `CatalogListCache.get/set` take the filter; Redis key carries it
- [x] Task: Routes e71bb69
  - [x] Red: CatalogRoutesSuite / CatalogValidationRoutesSuite: `status` query default/retired/all/invalid 400; PATCH/PUT status set/omitted/invalid 400; responses carry status; GET by id retired 200; DocsSuite: new param/field documented
  - [x] Green: endpoints, DTOs, `CatalogRules` status message, DELETE description
- [x] Task: Live verifier `scripts/verify-catalog-retire.sh` (sbt + fresh Postgres/Redis, warm cache) 709b71f; seed lookup fix (`status=all`) 0640271
- [x] Task: gluon contract tests: no new failures (5 red pre-existing since ADM-12/14, same before/after); `contract-deltas.md`; product.md 3a813d9
- [x] Task: Conductor - User Manual Verification 'REST and cache' (Protocol in workflow.md)
