# Contract deltas — seed-copy-media_20261209 (gluon ADM-13)

For the later Rust pass (`services/catalog-service-rs`). No API change here;
the seed now depends on ADM-12's fields (see
`archive/catalog-copy-media_20261209/contract-deltas.md`).

- `scripts/seed-watches.sh` POSTs and PUTs `longDescription`, `imageUrl`,
  `imageAlt`, and reads them back via `GET /catalogs/{id}` to decide on
  backfill.
- The Rust port (deployed on gluon-local as of 2026-12-09) ignores those
  fields (serde drops unknown fields), so `bin/reset-data` seeds a catalogue
  without copy/media there, and reruns re-PUT all 100 rows. It converges
  once the Rust port implements ADM-12.
- Seed data: `scripts/watches.json` (verified by
  `scripts/verify-seed-watches.sh`) can be shared by the Rust repo as-is.
