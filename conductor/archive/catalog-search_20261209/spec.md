# Spec: catalog-search (gluon ADM-18, US-28.8)

## Overview
Admin search on GET /catalogs: `q` matches name or SKU; combines with the existing `status` filter, pagination and `X-Total-Count` (ADM-15).

## Functional Requirements
1. `q` optional. Trimmed; blank = absent. Over 100 chars → 400 `{"error": "q must be at most 100 characters"}` (checked after pagination, then status).
2. Match: case-insensitive substring of `name` OR `sku`; `%`, `_`, `\` in q are literal (escaped ILIKE). ANDed with `status`; newest-first order and paging unchanged; `X-Total-Count` = matches.
3. Domain `CatalogSearch` (trimmed, non-blank, ≤100) + `CatalogError.InvalidSearch`; `CatalogStore.list(filter, search, limit, offset)` in both stores (absent search = pattern `%`). No index, no migration.
4. Searches bypass the Redis list cache (no read, no write; log `cache=bypass`); unsearched pages unchanged.
5. Logs never include the q text (only `q_length`).
6. REST docs per the approved TD-20 wording (below).
7. contract-deltas.md for the Rust port/tests/contract; product.md.

### Approved REST wording (TD-20, 2026-12-09)
- `q`: "Case-insensitive substring of `name` or `sku`; trimmed, blank = no search, at most 100 characters. Searches are not cached." example "submariner"
- X-Total-Count: "Total entries matching `status` and `q`, independent of limit/offset."
- 400: "`limit` outside 1–100, `offset` < 0, `status` not active, retired or all, or `q` over 100 characters."
- Endpoint description sentence: "Optional `q` searches name and SKU (admin search). Unsearched pages are cached per (status, limit, offset) with a 60s default TTL; every write invalidates all cached pages; falls back to Postgres if Redis fails. Bad limit/offset/status/q → 400."

## Acceptance Criteria
- Domain suite: trim/blank/length; store suites (in-memory + Postgres): name/SKU substring, case-insensitive, literal `%`/`_`, AND status, totals, paging; route suite: 400 order, X-Total-Count, cache bypass (counting cache), docs text.
- Live `scripts/verify-catalog-search.sh` (sbt + fresh Postgres/Redis): seeded entries, searches incl. retired + all, `%` literal, 400, Redis has no search keys.

## Out of Scope
gshop search UI (ADM-19), indexes/full-text, Rust port.
