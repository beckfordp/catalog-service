# Plan: catalog copy/media + unique SKU (gluon ADM-12, ADM-14)

## Phase 1: Copy and media fields (ADM-12) [checkpoint: 796daa1]
- [x] Task: tests first — `CatalogRulesSuite`: valid/invalid `imageUrl` (http, relative, no host, >2048), `imageAlt` required with URL / ≤300 / rejected without URL, `longDescription` uncapped (red) → `CatalogRules` + messages; green 623fc2d
- [x] Task: tests first — `MigrationsSuite` + `CatalogStorePostgresSuite`: V2 columns round-trip incl. None; store in-memory/Postgres create/update full-replace clears fields (red) → V2 migration (columns), `Catalog`/`CatalogDetails`/`NewCatalog` fields, skunk codecs; green 758523e
- [x] Task: tests first — `CatalogRoutesSuite`: POST/GET/PATCH/PUT round-trip three fields; omitted on PATCH clears; `GET /catalogs` omits `longDescription`; 400s on invalid media (red) → DTO fields, `CatalogSummaryResponse` for list, cache entry stores summaries; green fdd958e
- [x] Task: REST docs — descriptions/examples for new fields + summary DTO; `CatalogDocsSuite` green eeaaff5
- [x] Task: Conductor - User Manual Verification 'Phase 1: Copy and media fields' (Protocol in workflow.md) — scripts/verify-catalog-copy-media.sh

## Phase 2: Unique SKU (ADM-14a) [checkpoint: b2b9fa3]
- [x] Task: tests first — Postgres suite: second insert same SKU → `SkuAlreadyExists`; in-memory store same; route POST duplicate → 409 `ErrorResponse` (red) → unique index migration (V3 or folded into V2), 23505 → `SkuAlreadyExists`, 409 output + docs; green cc02a49
- [x] Task: Conductor - User Manual Verification 'Phase 2: Unique SKU' (Protocol in workflow.md) — scripts/verify-catalog-copy-media.sh

## Phase 3: List cache invalidation (ADM-14b) [checkpoint: 5d9eceb]
- [x] Task: tests first — `CatalogListCacheSuite` (Redis): `invalidate` bumps generation, old page misses; in-memory same contract; route suite: create/update/delete then list reflects change immediately; fallback suite: invalidate error logged WARN, write still 2xx (red) → `CatalogListCache.invalidate` (gen key, keys `catalog:list:g{gen}:{limit}:{offset}`), metered passthrough, routes call after successful writes; green 71db5fa
- [x] Task: Conductor - User Manual Verification 'Phase 3: List cache invalidation' (Protocol in workflow.md) — scripts/verify-catalog-copy-media.sh

## Phase 4: Docs and contract deltas [checkpoint: b869c1d]
- [x] Task: `product.md` (domain model, unique SKU, write-invalidated cache); README examples (fix stale drift) c258864
- [x] Task: `contract-deltas.md` in track for Rust pass — new fields + validation, summary list shape, 409, cache-invalidation semantics f642bb3
- [x] Task: Conductor - User Manual Verification 'Phase 4: Docs and contract deltas' (Protocol in workflow.md) — scripts/verify-rest-docs.sh

## Phase: Review Fixes
- [x] Task: Apply review suggestions 1891854 — High: Try.toOption → Either.catchOnly (§5); Lows noted, not changed (409 client decode via message; 2 Redis round trips per list read)
