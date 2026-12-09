# Plan: catalog-operator-token_20261209

## Phase 1: Gate writes [checkpoint: c72b821]
- [x] Task: REST 401 wording → user approval (TD-20) (approved 2026-12-09)
- [x] Task: OperatorAuth + config (red: OperatorAuthSuite, config suite; green: copy + conf + stale comment) 3a1ab50
- [x] Task: Routes gated (red: route suites 401/2xx/order, docs suite; green: endpoints take `Authorization`, Main wiring, existing tests send the token) 52ce996
- [x] Task: CORS allows Authorization (red/green CorsSuite) 46b17b4
- [x] Task: Conductor - User Manual Verification 'Gate writes' (Protocol in workflow.md)

## Phase 2: Callers and live check [checkpoint: bfac501]
- [x] Task: seed + verify scripts send the token; `verify-catalog-operator-token.sh`; run them all live fa5ceb4
- [x] Task: contract-deltas.md, product.md 0eeb99e
- [x] Task: Conductor - User Manual Verification 'Callers and live check' (Protocol in workflow.md)

## Phase: Review Fixes
- [x] Task: Apply review suggestions 02ce105
