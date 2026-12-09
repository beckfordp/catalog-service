# Spec: catalog copy/media fields + unique SKU (gluon ADM-12, ADM-14)

## Overview
gshop admin Catalogue and storefront overlay need product copy and image data
from catalog-service. Add `longDescription`, `imageUrl`, `imageAlt`; enforce
unique SKU; make writes visible immediately in cached list pages. Scala service
only, gshop-specific; contract deltas recorded for later Rust pass.

## Functional Requirements
1. **Migration V2**: nullable `long_description TEXT`, `image_url TEXT`,
   `image_alt TEXT`; unique index on `sku`. Schema-only, no backfill
   (reset + reseed).
2. **Domain**: `Catalog`/`CatalogDetails` gain `longDescription`, `imageUrl`,
   `imageAlt` as `Option[String]`.
3. **DTOs**: `CreateCatalogRequest` and `UpdateCatalogRequest` gain the three
   optional fields. Update = full replace (PATCH and PUT): omitted/null clears.
4. **Responses**: `GET/POST/PATCH/PUT /catalogs[/{id}]` → `CatalogResponse`
   with all three. `GET /catalogs` → new `CatalogSummaryResponse` (card fields
   + `imageUrl`/`imageAlt`, **no** `longDescription`). List cache stores
   summaries.
5. **Validation** (`CatalogRules`, 400 `InvalidCatalog`): `imageUrl` if present
   → absolute `https` URL with host, ≤2048 chars; `imageUrl` present →
   `imageAlt` non-blank, ≤300 chars; `imageAlt` without `imageUrl` rejected;
   `longDescription` no cap, may be empty.
6. **Unique SKU**: new `SkuAlreadyExists(sku)` error; store maps Postgres
   23505 on sku index → it; `POST` → **409** `ErrorResponse`.
7. **Cache invalidation**: list keys include a generation read from
   `catalog:list:gen`; `POST`/`PATCH`/`PUT`/successful `DELETE` →
   `INCR` generation. Old keys expire via TTL. Redis error on invalidate or
   generation read → logged, request still succeeds (read falls back to
   Postgres, TD-16.4 pattern). In-memory cache implements same contract.
8. **REST docs**: all new fields, DTO and 409 described with examples;
   `Docs.undocumented` stays empty.

## Non-Functional Requirements
- TDD; scalafmt clean; testcontainers for Postgres/Redis paths.
- No regression in existing metrics (`catalog.cache.requests`).

## Acceptance Criteria
- Create/get round-trips all three fields; list omits `longDescription`.
- Each invalid URL/alt/length case → 400 with message.
- Duplicate SKU POST → 409; Postgres suite proves constraint.
- After create/update/delete, next `GET /catalogs` reflects change without
  waiting TTL.
- Redis down during invalidate doesn't fail the write.
- `product.md` updated (domain model, cache no longer TTL-only); contract
  deltas listed in track for Rust pass.

## Out of Scope
- Seed/backfill (ADM-13), retire/status (ADM-15), operator token (ADM-16),
  search (ADM-18), Rust port, gshop changes.
