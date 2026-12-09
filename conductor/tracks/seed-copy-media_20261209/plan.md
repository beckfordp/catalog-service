# Plan: seed-copy-media_20261209

## Phase 1: Seed data file
- [x] Task: Write offline verifier (red) 81c41f7
  - [ ] `scripts/verify-seed-watches.sh`: asserts watches.json has 100 entries in WATCHES order, unique SKUs, CatalogRules-valid fields, imageUrl = photo `WATCH_IMAGE_IDS[i % 60]` (ids parsed from gshop `watchImages.ts`)
  - [ ] Run → fails (no watches.json)
- [~] Task: Draft 5 sample long descriptions → user approves tone
- [ ] Task: Generate `scripts/watches.json` (green)
  - [ ] Convert existing 100 WATCHES rows + round-robin image ids + alt text (one-off python, not committed)
  - [ ] Write all 100 longDescriptions in approved style
  - [ ] Verifier passes
- [ ] Task: Conductor - User Manual Verification 'Seed data file' (Protocol in workflow.md)

## Phase 2: Seed script create + backfill
- [ ] Task: Rewrite `seed-watches.sh` to read watches.json
  - [ ] POST new SKUs with all fields; mktemp for response files
  - [ ] Existing SKUs: GET /catalogs/{id}; PUT filling only absent longDescription / image pair; else skip
  - [ ] Counts created/backfilled/skipped/failed; inventory backfill unchanged; exit 1 on failure
  - [ ] Header comment refreshed; `bash -n` + shellcheck clean
- [ ] Task: Live verification on gluon-local
  - [ ] Pre-ADM-12 rows → run → 100 backfilled; rerun → 0 created / 0 backfilled
  - [ ] Operator-edited row (custom longDescription) untouched by rerun
  - [ ] Reset catalog DB → run → 100 created with copy+media; spot-check `GET /catalogs/{id}`
- [ ] Task: Update conductor docs (product.md seed note)
- [ ] Task: Conductor - User Manual Verification 'Seed script create + backfill' (Protocol in workflow.md)
