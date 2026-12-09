#!/usr/bin/env bash
# SPDX-License-Identifier: MIT

set -euo pipefail

# Verifies track catalog-retire_20261209 (gluon ADM-15) against a real sbt run
# instance on fresh Postgres + Redis: retire/restore via PATCH `status`, the
# GET /catalogs `status` filter (default active) with per-filter
# X-Total-Count, warm Redis pages updated immediately, retired entries still
# readable by id, 400s for unknown statuses, DELETE still a hard delete.
#
# Requires: sbt, Docker, curl, python3, GITHUB_TOKEN/GITHUB_ACTOR set
# (purerestlib resolution).
#
# Usage: ./scripts/verify-catalog-retire.sh

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

SBT_PID=""
BASE="http://localhost:8080"
LOG="/tmp/catalog-service-verify-retire.log"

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

# list QUERY - prints "<skus sorted newest-first as python list>|<X-Total-Count>".
list() {
  local headers body
  headers="$(mktemp)"
  body="$(curl -s -D "$headers" "$BASE/catalogs$1")"
  printf '%s|%s\n' "$(json '[x["sku"] for x in d]' <<<"$body")" \
    "$(tr -d '\r' <"$headers" | awk -F': ' 'tolower($1)=="x-total-count"{print $2}')"
  rm -f "$headers"
}
create() {
  local r
  r="$(req POST /catalogs "{\"name\":\"$1\",\"description\":\"\",\"priceCents\":1,\"sku\":\"$1\"}")"
  [ "$(status_of "$r")" = "201" ] || fail "POST $1 -> $(status_of "$r")"
  body_of "$r" | json 'd["id"]'
}
patch_status() { # id name status-json-fragment
  req PATCH "/catalogs/$1" "{\"name\":\"$2\",\"description\":\"\",\"priceCents\":1$3}"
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

echo
echo "3. Retire"
A="$(create retire-a)"
B="$(create retire-b)"
C="$(create retire-c)"
[ "$(body_of "$(req GET "/catalogs/$A")" | json 'd["status"]')" = "active" ] || fail "new entry not active"
ok "new entries are active"
list "" >/dev/null && list "?status=retired" >/dev/null # warm Redis pages
r="$(patch_status "$B" retire-b ',"status":"retired"')"
[ "$(status_of "$r")" = "200" ] && [ "$(body_of "$r" | json 'd["status"]')" = "retired" ] \
  || fail "PATCH retire: $(status_of "$r") $(body_of "$r")"
ok "PATCH status retired -> 200 retired"
[ "$(list "")" = "['retire-c', 'retire-a']|2" ] || fail "default list after retire: $(list "")"
ok "default list hides it immediately (warm cache), X-Total-Count=2"
[ "$(list "?status=retired")" = "['retire-b']|1" ] || fail "retired list: $(list "?status=retired")"
ok "status=retired -> [retire-b], X-Total-Count=1"
[ "$(list "?status=all")" = "['retire-c', 'retire-b', 'retire-a']|3" ] || fail "all list: $(list "?status=all")"
ok "status=all -> all three, X-Total-Count=3"
r="$(req GET "/catalogs/$B")"
[ "$(status_of "$r")" = "200" ] && [ "$(body_of "$r" | json 'd["status"]')" = "retired" ] \
  || fail "GET retired by id: $(status_of "$r")"
ok "GET /catalogs/{id} still returns the retired entry"

echo
echo "4. Edits keep status; restore"
r="$(patch_status "$B" retire-b-edited '')"
[ "$(body_of "$r" | json '(d["name"], d["status"])')" = "('retire-b-edited', 'retired')" ] \
  || fail "PATCH without status: $(body_of "$r")"
ok "PATCH without status keeps it retired"
r="$(req PUT "/catalogs/$B" '{"name":"retire-b","description":"","priceCents":1,"status":"active"}')"
[ "$(body_of "$r" | json 'd["status"]')" = "active" ] || fail "PUT restore: $(body_of "$r")"
[ "$(list "")" = "['retire-c', 'retire-b', 'retire-a']|3" ] || fail "default list after restore: $(list "")"
ok "PUT status active restores it to the default list"

echo
echo "5. Rejections and DELETE"
r="$(req GET "/catalogs?status=deleted")"
[ "$(status_of "$r")" = "400" ] && [ "$(body_of "$r" | json 'd["error"]')" = "status must be one of active, retired, all" ] \
  || fail "bad filter: $(status_of "$r") $(body_of "$r")"
ok "GET /catalogs?status=deleted -> 400"
r="$(patch_status "$A" retire-a ',"status":"deleted"')"
[ "$(status_of "$r")" = "400" ] && [ "$(body_of "$r" | json 'd["error"]')" = "status must be one of active, retired" ] \
  || fail "bad body status: $(status_of "$r") $(body_of "$r")"
ok "PATCH status deleted -> 400"
[ "$(status_of "$(req DELETE "/catalogs/$C")")" = "204" ] || fail "DELETE"
[ "$(status_of "$(req GET "/catalogs/$C")")" = "404" ] || fail "GET after DELETE"
ok "DELETE still hard-deletes (204, then 404)"
grep -q "operators retire instead" <<<"$(req GET /docs/docs.yaml | sed '$d' | tr -s ' \n' ' ')" \
  || fail "docs lack DELETE guidance"
ok "docs carry the DELETE guidance"

echo
echo "All checks passed."
