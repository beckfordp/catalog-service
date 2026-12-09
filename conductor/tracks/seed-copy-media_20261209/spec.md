# Spec: seed-copy-media (gluon ADM-13)

## Overview
Move the demo catalogue's product imagery and copy into catalog-service's seed so catalog-service (not gshop) is the source of truth. Seed data moves to `scripts/watches.json`; `seed-watches.sh` creates new watches with `longDescription`/`imageUrl`/`imageAlt` and backfills existing rows idempotently.

## Functional Requirements
1. `scripts/watches.json`: array of 100 objects `{name, description, priceCents, sku, longDescription, imageUrl, imageAlt}`, in today's WATCHES order.
2. Images: watch i gets photo `WATCH_IMAGE_IDS[i % 60]` from gshop `watchImages.ts` (same mapping as today). `imageUrl` stored canonical, no size params: `https://images.unsplash.com/photo-<id>` (consumers add `?w=` per use, ADM-19).
3. `imageAlt`: honest, since photos are illustrative not the actual model — e.g. `"Illustrative photo of a luxury wristwatch, standing in for the <name>"`.
4. `longDescription`: 2–3 sentences (~40–70 words) per watch; 5 samples approved before all 100 written.
5. `seed-watches.sh`: reads the JSON (python3); new SKU → `POST /catalogs` with all fields; existing SKU → `GET /catalogs/{id}`, and if `longDescription` or `imageUrl` missing, `PUT` full record (seed copy/media filling only absent fields, keeping the row's existing name/description/price/other present fields). Never overwrite present values.
6. Summary counts: created / backfilled / skipped / failed; inventory backfill unchanged; exit 1 on any failure.
7. Header comment updated (drop stale "watchImages.ts doesn't exist yet").

## Non-Functional
- Idempotent: second run = 0 created, 0 backfilled.
- No new deps beyond bash/curl/python3. Temp files via `mktemp`, not fixed `/tmp` paths.

## Acceptance Criteria
- `scripts/verify-seed-watches.sh` (offline): JSON has 100 entries, unique SKUs, all CatalogRules-valid (https URL ≤ 2048, alt non-blank ≤ 300, longDescription non-empty), image ids match watchImages.ts round-robin.
- Live on gluon-local: run against existing pre-ADM-12 rows → 100 backfilled; rerun → all skipped; `GET /catalogs/{id}` shows copy+media; reset DB + run → 100 created with copy+media.

## Out of Scope
- gshop changes (removing `watchImages.ts`/mock, rendering `imageUrl`) — ADM-19.
- Operator token on seed writes — ADM-16.
- Stale `scripts/catalog-skus.txt` (unreferenced) — untouched.
- Object storage / self-hosted images.
