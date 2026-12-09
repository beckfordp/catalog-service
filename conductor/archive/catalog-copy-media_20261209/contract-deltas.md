# Contract deltas — catalog-copy-media_20261209 (gluon ADM-12, ADM-14)

Changes to catalog-service's external contract, for the later Rust pass
(`services/catalog-service-rs`). Scala service is the reference.

## Schema (Postgres)
- `V2__catalog_copy_and_media.sql`: nullable `long_description TEXT`,
  `image_url TEXT`, `image_alt TEXT`; check `catalog_image_url_alt_paired`
  = `(image_url IS NULL) = (image_alt IS NULL)`.
- `V3__catalog_sku_unique.sql`: unique index `catalog_sku_key` on `sku`.

## REST — request bodies
`POST /catalogs` (`CreateCatalogRequest`) and `PATCH`/`PUT /catalogs/{id}`
(`UpdateCatalogRequest`) gain three optional fields:

| Field | Type | Rule |
|---|---|---|
| `longDescription` | string? | uncapped, may be empty |
| `imageUrl` | string? | absolute `https` URL with host, ≤ 2048 chars |
| `imageAlt` | string? | required (non-blank, ≤ 300) when `imageUrl` set; rejected without it |

- `PATCH` and `PUT` are both **full replace**: omitted/null optional fields
  are cleared.
- Rule-break messages (400, `{"error": ...}`), exact text:
  - `imageAlt requires imageUrl`
  - `imageUrl must be an absolute https URL`
  - `imageUrl must be at most 2048 characters, got <n>`
  - `imageAlt must not be blank when imageUrl is set`
  - `imageAlt must be at most 300 characters, got <n>`
  - Check order: alt-without-url, then url length, then url form, then alt.

## REST — responses
- `CatalogResponse` (`POST`, `GET /catalogs/{id}`, `PATCH`, `PUT`) gains
  `longDescription`, `imageUrl`, `imageAlt` (nullable; image pair present
  together or not at all).
- `GET /catalogs` items are now `CatalogSummaryResponse`: same as
  `CatalogResponse` **without** `longDescription` (key absent, not null).
  `X-Total-Count` unchanged.

## REST — errors
- `POST /catalogs` with a SKU already in use → **409**
  `{"error": "sku already exists: <sku>"}`; nothing stored. Documented
  statuses for POST: 201, 400, 409.

## Caching semantics (`GET /catalogs`, Redis)
- Was TTL-only; now invalidated on every successful create/update/delete.
- Generation key `catalog-list:gen` (string integer, no TTL, `INCR` per
  write; missing = 0). Page keys `catalog-list:g<gen>:<limit>:<offset>`,
  value `{"catalogs":[CatalogSummaryResponse...],"total":<n>}`, TTL 60s
  default.
- A miss captures the generation **before** querying Postgres and caches the
  page under that generation (closes the write-during-read race).
- Redis read error → serve from Postgres, don't cache. Redis write or
  invalidate error → log WARN (`cache=write_error` / `invalidate_error`),
  request unaffected.
- Rust and Scala must agree on these keys if they ever share a Redis.

## Not changed
- No Kafka events (catalog still publishes/consumes nothing).
- `sku` still create-only; ids, pagination, 404s unchanged.
