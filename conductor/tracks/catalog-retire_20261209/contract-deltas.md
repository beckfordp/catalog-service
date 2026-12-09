# Contract deltas — catalog-retire_20261209 (gluon ADM-15)

Changes to catalog-service's external contract, for the later Rust pass
(`services/catalog-service-rs`). Scala service is the reference.

## Schema (Postgres)
- `V4__catalog_status.sql`: `status TEXT NOT NULL DEFAULT 'active'`, check
  `catalog_status_check` = `status IN ('active','retired')`; index
  `catalog_status_created_at_id_idx` on `(status, created_at DESC, id DESC)`.

## REST
- `CatalogResponse` and `CatalogSummaryResponse` gain `status` (string,
  `active`|`retired`), after `imageAlt`.
- `POST /catalogs`: no `status` input; always `active`.
- `PATCH`/`PUT /catalogs/{id}` (`UpdateCatalogRequest`): optional `status`.
  Omitted/null = **unchanged** (unlike the other optional fields, which are
  cleared). Unknown value → 400 `{"error": "status must be one of active, retired"}`,
  checked after the existing field rules (name, price, image).
- `GET /catalogs`: optional query `status` = `active` (default) | `retired`
  | `all`. Filters page and `X-Total-Count`. Unknown → 400
  `{"error": "status must be one of active, retired, all"}`; pagination
  errors are checked first (`Invalid pagination parameters`).
- `GET /catalogs/{id}`: returns retired entries (200, with `status`).
- `DELETE /catalogs/{id}`: unchanged hard delete (doc text now steers
  operators to retire).

## Redis
- List page key: `catalog-list:g<gen>:<status>:<limit>:<offset>`, where
  `<status>` is `active`|`retired`|`all`. Generation handling unchanged.

## Seed
- `scripts/seed-watches.sh` lists with `status=all` to find existing SKUs.

## Contract harness (tests/contract)
- Catalog checks were already 5 red against Scala before this track (they
  predate ADM-12/14: response keys, 409 on reused SKU, `g`-prefixed cache
  keys, plus asyncapi 404 and a readiness timeout). Same 5 after ADM-15;
  none new. Re-capture/update is harness work, not done here.
