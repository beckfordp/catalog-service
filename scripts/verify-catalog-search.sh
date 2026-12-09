#!/usr/bin/env bash
# SPDX-License-Identifier: MIT

set -euo pipefail
# Verifies track catalog-search_20261209 (gluon ADM-18, US-28.8) against a
# real sbt run instance on fresh Postgres + Redis: GET /catalogs?q= matches
# name or SKU case-insensitively, combines with status and paging, counts
# matches in X-Total-Count, treats % literally, rejects a 101-char q (400),
# leaves no search pages in Redis (the cache bypass), and never logs the term.
#
# Requires: sbt, Docker, curl, python3, GITHUB_TOKEN/GITHUB_ACTOR set.
#
# Usage: ./scripts/verify-catalog-search.sh

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

SBT_PID=""
BASE="http://localhost:8080"
LOG="/tmp/catalog-service-verify-search.log"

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

# req METHOD PATH AUTH [BODY] - prints "<status>\n<body>"; AUTH is the raw
# Authorization header value, or empty for none.
req() {
  local method="$1" path="$2" auth="$3" body="${4:-}"
  local args=(-s -w '\n%{http_code}' -X "$method")
  [ -n "$auth" ] && args+=(-H "Authorization: $auth")
  [ -n "$body" ] && args+=(-H 'Content-Type: application/json' -d "$body")
  curl "${args[@]}" "$BASE$path"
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

AUTH="Bearer ${OPERATOR_TOKEN:-dev-operator-token}"
TERM_MARK="Seamaster"

# list QUERY - prints "<total> <sku,sku,...>" for GET /catalogs?QUERY.
list() {
  curl -s -D "$WORK_HEADERS" "$BASE/catalogs?$1" | json '",".join(x["sku"] for x in d)' \
    | { read -r skus; total="$(tr -d '\r' <"$WORK_HEADERS" | awk -F': ' 'tolower($1)=="x-total-count"{print $2}')"; echo "$total $skus"; }
}
expect() {
  if [ "$2" = "$3" ]; then ok "$1 -> $3"; else fail "$1: expected '$3', got '$2'"; fi
}
WORK_HEADERS="$(mktemp)"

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
echo "3. Seeding (one retired)"
for entry in "Rolex Submariner|watch-rolex-submariner" "Omega Seamaster|watch-omega-seamaster" \
  "Tudor Black Bay|watch-tudor-bb" "Sale 50% off|promo-50" "Sale 500|promo-500"; do
  IFS='|' read -r name sku <<<"$entry"
  r="$(req POST /catalogs "$AUTH" "{\"name\":\"$name\",\"description\":\"\",\"priceCents\":100,\"sku\":\"$sku\"}")"
  [ "$(status_of "$r")" = "201" ] || fail "create $sku: $(status_of "$r")"
  [ "$sku" = "watch-omega-seamaster" ] && OMEGA="$(body_of "$r" | json 'd["id"]')"
  sleep 0.05
done
r="$(req PATCH "/catalogs/$OMEGA" "$AUTH" '{"name":"Omega Seamaster","description":"","priceCents":100,"status":"retired"}')"
[ "$(status_of "$r")" = "200" ] || fail "retire: $(status_of "$r")"
ok "5 entries, Seamaster retired"

echo
echo "4. Searches"
expect "q=SUBMARINER" "$(list 'q=SUBMARINER')" "1 watch-rolex-submariner"
expect "q=tudor-bb (sku)" "$(list 'q=tudor-bb')" "1 watch-tudor-bb"
expect "q=watch (active default)" "$(list 'q=watch')" "2 watch-tudor-bb,watch-rolex-submariner"
expect "q=watch&status=all" "$(list 'q=watch&status=all')" "3 watch-tudor-bb,watch-omega-seamaster,watch-rolex-submariner"
expect "q=$TERM_MARK&status=retired" "$(list "q=$TERM_MARK&status=retired")" "1 watch-omega-seamaster"
expect "q=watch&limit=1&offset=1" "$(list 'q=watch&limit=1&offset=1')" "2 watch-rolex-submariner"
expect "q=50%25 (literal %)" "$(list 'q=50%25')" "1 promo-50"
expect "q=%20%20 (blank = no search)" "$(list 'q=%20%20')" "$(list '')"
expect "q=zzz" "$(list 'q=zzz')" "0 "

echo
echo "5. Validation, cache and logs"
long="$(python3 -I -c 'print("a"*101)')"
r="$(req GET "/catalogs?q=$long" "")"
[ "$(status_of "$r")" = "400" ] && [ "$(body_of "$r" | json 'd["error"]')" = "q must be at most 100 characters" ] \
  || fail "101-char q: $(status_of "$r") $(body_of "$r")"
ok "101-char q -> 400"
keys="$("${COMPOSE[@]}" exec -T redis redis-cli --scan --pattern 'catalog-list:g*' | tr -d '\r' | grep -v ':gen$' | sort | tr '\n' ' ')"
[ "$keys" = "catalog-list:g$("${COMPOSE[@]}" exec -T redis redis-cli get catalog-list:gen | tr -d '\r'):active:20:0 " ] \
  || fail "unexpected cache keys: '$keys'"
ok "only the unsearched page is cached ($keys)"
# The local console pattern omits structured fields, so the bypass shows in
# Redis above, not here; this only proves the term never reaches the log.
! grep -q "$TERM_MARK" "$LOG" || fail "search term appears in the log"
ok "search term never logged"

rm -f "$WORK_HEADERS"
echo
echo "All checks passed."
