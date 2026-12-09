# Contract deltas — catalog-operator-token_20261209 (gluon ADM-16)

Changes to catalog-service's external contract, for the later Rust pass
(`services/catalog-service-rs`) and the tests/contract harness. Scala service
is the reference.

## Config
- `operator-auth { token, operator-id }`; env `OPERATOR_TOKEN` (default
  `dev-operator-token`), `OPERATOR_ID` (default `dev-operator`). Values are
  trimmed; a blank token rejects every write. Same block as inventory/payment.

## REST
- `POST /catalogs`, `PATCH`/`PUT`/`DELETE /catalogs/{id}`: header
  `Authorization: Bearer <token>` (scheme case-insensitive, constant-time
  compare). Missing, other scheme, empty or wrong → `401
  {"error": "Invalid operator token"}`, checked **before** body validation and
  lookup (401, then 400/404/409). No state change, no cache invalidation.
  Exception: tapir decode failures (malformed JSON body, malformed UUID
  path) still return 400 before the token is checked; they change nothing.
- Reads (`GET /catalogs`, `GET /catalogs/{id}`, docs, health) unchanged, open.
- Docs: each write documents the `Authorization` header and a 401 variant
  ("The operator token is absent, malformed or does not match.") and its
  description ends "Needs the operator token; checked before anything else
  (401, then 400/404/409)."
- CORS: `Access-Control-Allow-Headers` now includes `Authorization`.
- Logging: rejected writes log WARN "Operator token rejected" with
  method/path (/catalog_id); the token is never logged.

## Callers
- `scripts/seed-watches.sh` sends `OPERATOR_TOKEN` (default
  `dev-operator-token`) on catalogue POST/PUT; inventory calls unchanged.
- **tests/contract** (not updated here): its catalog functional checks POST
  without a token, so they will 401 against this service; they need the
  header (and are already behind on ADM-12/14/15).
- **gshop** admin writes need the header (gluon ADM-19).
- gluon-local runs `catalog-service-rs`, which has no gate yet.
