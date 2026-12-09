#!/usr/bin/env bash
# SPDX-License-Identifier: MIT

set -euo pipefail

# Verifies track catalog-copy-media_20261209 (gluon ADM-12/14) against a real
# sbt run instance on fresh Postgres + Redis:
#   Phase 1 - longDescription/imageUrl/imageAlt round-trip, list summary shape,
#             full-replace clearing, image validation 400s, docs schema.
#   Phase 2 - duplicate SKU -> 409, nothing stored; docs list 409.
#   Phase 3 - with the real Redis cache warm, create/update/delete show up in
#             the next GET /catalogs immediately (no TTL wait).
#
# Requires: sbt, Docker, curl, python3, GITHUB_TOKEN/GITHUB_ACTOR set
# (purerestlib resolution).
#
# Usage: ./scripts/verify-catalog-copy-media.sh

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

SBT_PID=""
BASE="http://localhost:8080"
LOG="/tmp/catalog-service-verify-copy-media.log"

POSTGRES_HOST_PORT="${CATALOG_VERIFY_POSTGRES_PORT:-55432}"
REDIS_HOST_PORT="${CATALOG_VERIFY_REDIS_PORT:-56379}"
OVERRIDE="$(mktemp)"
cat >"$OVERRIDE" <<YAML
services:
  postgres:
    ports: !override
      - "${POSTGRES_HOST_PORT}:5432"
  redis:
    ports: !override
      - "${REDIS_HOST_PORT}:6379"
YAML
COMPOSE=(docker compose -f docker-compose.yml -f "$OVERRIDE")

cleanup() {
  echo
  echo "Cleaning up..."
  if [ -n "$SBT_PID" ]; then
    pkill -9 -P "$SBT_PID" >/dev/null 2>&1 || true
    kill -9 "$SBT_PID" >/dev/null 2>&1 || true
  fi
  "${COMPOSE[@]}" down -v >/dev/null 2>&1 || true
  rm -f "$OVERRIDE"
}
trap cleanup EXIT

fail() { echo "   FAIL: $*" >&2; exit 1; }
ok() { echo "   OK: $*"; }

# json <python expr over `d`> - reads JSON from stdin.
json() { python3 -I -c "import json,sys; d=json.load(sys.stdin); print($1)"; }

# req METHOD PATH [BODY] - prints "<status>\n<body>"; sends the dev operator
# token (gluon ADM-16), which reads ignore.
req() {
  local method="$1" path="$2" body="${3:-}"
  local auth="Authorization: Bearer ${OPERATOR_TOKEN:-dev-operator-token}"
  if [ -n "$body" ]; then
    curl -s -w '\n%{http_code}' -X "$method" -H 'Content-Type: application/json' \
      -H "$auth" -d "$body" "$BASE$path"
  else
    curl -s -w '\n%{http_code}' -X "$method" -H "$auth" "$BASE$path"
  fi
}
status_of() { tail -n1 <<<"$1"; }
body_of() { sed '$d' <<<"$1"; }

wait_ready() {
  for _ in $(seq 1 120); do
    [ "$(curl -s -o /dev/null -w '%{http_code}' "$BASE/health" || true)" = "200" ] && return 0
    sleep 1
  done
  fail "catalog-service did not become ready in time (see $LOG)"
}

echo "1. docker compose up (fresh volumes; host ports $POSTGRES_HOST_PORT/$REDIS_HOST_PORT)..."
"${COMPOSE[@]}" down -v >/dev/null 2>&1 || true
"${COMPOSE[@]}" up -d --wait --wait-timeout 90
ok "postgres/redis healthy"

echo
echo "2. Starting catalog-service (sbt run)..."
POSTGRES_PORT="$POSTGRES_HOST_PORT" REDIS_URI="redis://localhost:$REDIS_HOST_PORT" \
  sbt run </dev/null >"$LOG" 2>&1 &
SBT_PID=$!
wait_ready
ok "ready on :8080"

IMG="https://images.unsplash.com/photo-1523170335258-f5ed11844a49?w=800"
FULL='{"name":"Submariner","description":"Diver","priceCents":950000,"sku":"verify-sub-1",
"longDescription":"Launched in 1953.","imageUrl":"'"$IMG"'","imageAlt":"A Submariner"}'

echo
echo "3. Phase 1 - copy and media fields"
r="$(req POST /catalogs "$FULL")"
[ "$(status_of "$r")" = "201" ] || fail "POST full -> $(status_of "$r"): $(body_of "$r")"
ID="$(body_of "$r" | json 'd["id"]')"
ok "POST with copy+image -> 201 ($ID)"

r="$(req GET "/catalogs/$ID")"
got="$(body_of "$r" | json '(d["longDescription"], d["imageUrl"], d["imageAlt"])')"
[ "$got" = "('Launched in 1953.', '$IMG', 'A Submariner')" ] || fail "GET by id fields: $got"
ok "GET /catalogs/{id} returns longDescription/imageUrl/imageAlt"

r="$(req GET /catalogs)"
got="$(body_of "$r" | json '[(x["imageUrl"], "longDescription" in x) for x in d if x["id"]=="'"$ID"'"]')"
[ "$got" = "[('$IMG', False)]" ] || fail "list item shape: $got"
ok "GET /catalogs item has imageUrl, no longDescription"

r="$(req PATCH "/catalogs/$ID" '{"name":"Submariner","description":"Diver","priceCents":950000}')"
got="$(body_of "$r" | json '(d.get("longDescription"), d.get("imageUrl"), d.get("imageAlt"))')"
[ "$(status_of "$r")" = "200" ] && [ "$got" = "(None, None, None)" ] || fail "PATCH clear: $(status_of "$r") $got"
ok "PATCH omitting copy/image clears them"

r="$(req POST /catalogs '{"name":"X","description":"","priceCents":1,"sku":"verify-bad-1","imageUrl":"http://example.com/a.jpg","imageAlt":"A"}')"
[ "$(status_of "$r")" = "400" ] && [ "$(body_of "$r" | json 'd["error"]')" = "imageUrl must be an absolute https URL" ] \
  || fail "http url: $(status_of "$r") $(body_of "$r")"
ok "POST http imageUrl -> 400"

r="$(req POST /catalogs '{"name":"X","description":"","priceCents":1,"sku":"verify-bad-2","imageAlt":"A"}')"
[ "$(status_of "$r")" = "400" ] && [ "$(body_of "$r" | json 'd["error"]')" = "imageAlt requires imageUrl" ] \
  || fail "alt without url: $(status_of "$r") $(body_of "$r")"
ok "POST imageAlt without imageUrl -> 400"

r="$(req GET /docs/docs.yaml)"
grep -q "CatalogSummaryResponse" <<<"$(body_of "$r")" || fail "docs lack CatalogSummaryResponse"
ok "docs expose CatalogSummaryResponse"

echo
echo "4. Phase 2 - unique SKU"
before="$(req GET /catalogs | sed '$d' | json 'len(d)')"
r="$(req POST /catalogs "$FULL")"
[ "$(status_of "$r")" = "409" ] && [ "$(body_of "$r" | json 'd["error"]')" = "sku already exists: verify-sub-1" ] \
  || fail "duplicate sku: $(status_of "$r") $(body_of "$r")"
ok "POST duplicate sku -> 409"
after="$(req GET /catalogs | sed '$d' | json 'len(d)')"
# Redis may serve the pre-write page until its TTL (no write invalidation
# before Phase 3), so compare against Postgres-truthful X-Total-Count instead.
total="$(curl -s -D - -o /dev/null "$BASE/catalogs?limit=100&offset=1" | tr -d '\r' | awk -F': ' 'tolower($1)=="x-total-count"{print $2}')"
[ "$total" = "1" ] || fail "duplicate stored: X-Total-Count=$total (before=$before after=$after)"
ok "duplicate not stored (X-Total-Count=1)"
grep -q "'409'" <<<"$(req GET /docs/docs.yaml | sed '$d')" || fail "docs lack 409"
ok "docs list 409"

echo
echo "5. Phase 3 - list cache invalidated on every write"
list_names() { req GET "/catalogs?limit=50&offset=0" | sed '$d' | json 'sorted(x["name"] for x in d)'; }
list_names >/dev/null # warm the cache for this page
list_names >/dev/null # (second read is a Redis hit)
r="$(req POST /catalogs '{"name":"Explorer","description":"","priceCents":1,"sku":"verify-exp-1"}')"
[ "$(status_of "$r")" = "201" ] || fail "POST explorer: $(status_of "$r")"
EXP="$(body_of "$r" | json 'd["id"]')"
[ "$(list_names)" = "['Explorer', 'Submariner']" ] || fail "after create: $(list_names)"
ok "create visible in cached list immediately"
req PATCH "/catalogs/$EXP" '{"name":"Explorer II","description":"","priceCents":1}' >/dev/null
[ "$(list_names)" = "['Explorer II', 'Submariner']" ] || fail "after patch: $(list_names)"
ok "update visible in cached list immediately"
req DELETE "/catalogs/$EXP" >/dev/null
[ "$(list_names)" = "['Submariner']" ] || fail "after delete: $(list_names)"
ok "delete visible in cached list immediately"
gen="$("${COMPOSE[@]}" exec -T redis redis-cli GET catalog-list:gen | tr -d '\r')"
[ -n "$gen" ] && [ "$gen" -ge 3 ] || fail "generation key: '$gen'"
ok "Redis generation key advanced (catalog-list:gen=$gen)"

echo
echo "All checks passed."
