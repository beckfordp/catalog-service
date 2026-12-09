# Plan: seed-copy-media_20261209

## Phase 1: Seed data file [checkpoint: f4fc57d]
- [x] Task: Write offline verifier (red) 81c41f7
  - [x] `scripts/verify-seed-watches.sh`: asserts watches.json has 100 entries in WATCHES order, unique SKUs, CatalogRules-valid fields, imageUrl = photo `WATCH_IMAGE_IDS[i % 60]` (ids parsed from gshop `watchImages.ts`)
  - [x] Run → fails (no watches.json)
- [x] Task: Draft 5 sample long descriptions → user approves tone
- [x] Task: Generate `scripts/watches.json` (green) 63a1d11
  - [x] Convert existing 100 WATCHES rows + round-robin image ids + alt text (one-off python, not committed)
  - [x] Write all 100 longDescriptions in approved style
  - [x] Verifier passes
- [x] Task: Conductor - User Manual Verification 'Seed data file' (Protocol in workflow.md)

## Phase 2: Seed script create + backfill [checkpoint: 767b303]
- [x] Task: Rewrite `seed-watches.sh` to read watches.json cbd608f
  - [x] POST new SKUs with all fields; mktemp for response files
  - [x] Existing SKUs: GET /catalogs/{id}; PUT filling only absent longDescription / image pair; else skip
  - [x] Counts created/backfilled/skipped/failed; inventory backfill unchanged; exit 1 on failure
  - [x] Header comment refreshed; `bash -n` + shellcheck clean
- [x] Task: Live verification (`scripts/verify-seed-watches-live.sh`: sbt run + fresh Postgres/Redis; gluon-local runs catalog-service-rs, no ADM-12 fields yet) e1874d5
  - [x] Pre-ADM-12 rows → run → 100 backfilled; rerun → 0 created / 0 backfilled
  - [x] Operator-edited row (custom longDescription) untouched by rerun
  - [x] Reset catalog DB → run → 100 created with copy+media; spot-check `GET /catalogs/{id}`
- [x] Task: Update conductor docs (product.md seed note) c16e3c6
- [x] Task: Conductor - User Manual Verification 'Seed script create + backfill' (Protocol in workflow.md)

## Phase: Review Fixes
- [x] Task: Apply review suggestions 9a26680
