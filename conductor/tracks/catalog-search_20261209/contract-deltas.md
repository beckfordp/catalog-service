# Contract deltas — catalog-search_20261209 (gluon ADM-18)

Changes to catalog-service's external contract, for the later Rust pass
(`services/catalog-service-rs`) and the tests/contract harness. Scala service
is the reference.

## REST — `GET /catalogs`
- New optional query `q`: trimmed; empty or blank = no search. Matches when
  `name` or `sku` contains the term, case-insensitively (Postgres `ILIKE`).
  `%`, `_` and `\` in the term are literal.
- ANDed with `status` (default `active`); order (`created_at DESC, id DESC`),
  `limit`/`offset` unchanged; `X-Total-Count` counts matches.
- `q` over 100 characters (after trimming) → `400 {"error": "q must be at
  most 100 characters"}`. Checked after pagination, then `status`: each
  earlier error wins.
- Docs: `q` described as "Case-insensitive substring of `name` or `sku`;
  trimmed, blank = no search, at most 100 characters. Searches are not
  cached." (example `submariner`); X-Total-Count "Total entries matching
  `status` and `q`, independent of limit/offset."; 400 "`limit` outside 1–100,
  `offset` < 0, `status` not active, retired or all, or `q` over 100
  characters."; description sentence "Optional `q` searches name and SKU
  (admin search). Unsearched pages are cached per (status, limit, offset)
  with a 60s default TTL; every write invalidates all cached pages; falls
  back to Postgres if Redis fails. Bad limit/offset/status/q → 400."

## Redis
- Searches neither read nor write the list cache; keys unchanged.

## Logging
- A search logs `cache=bypass` and `q_length`; the term itself is never
  logged. An over-long `q` logs WARN "Invalid search" with `q_length`.

## Schema
- None (no index; seq scan at catalogue scale, ADR 0015 budget).
