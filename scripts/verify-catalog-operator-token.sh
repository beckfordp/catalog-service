#!/usr/bin/env bash
# SPDX-License-Identifier: MIT

set -euo pipefail

# Verifies track catalog-operator-token_20261209 (gluon ADM-16, US-28.6)
# against a real sbt run instance on fresh Postgres + Redis, started with a
# non-default OPERATOR_TOKEN: every write is 401 without it, with the default
# token or with another scheme, and 2xx with it; reads stay open; a CORS
# preflight allows Authorization; the token never reaches the log.
#
# Requires: sbt, Docker, curl, python3, GITHUB_TOKEN/GITHUB_ACTOR set
# (purerestlib resolution).
#
# Usage: ./scripts/verify-catalog-operator-token.sh

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

SBT_PID=""
BASE="http://localhost:8080"
LOG="/tmp/catalog-service-verify-operator-token.log"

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

TOKEN="verify-operator-token-$RANDOM"
GOOD="Bearer $TOKEN"
BODY='{"name":"gate","description":"","priceCents":1,"sku":"gate-1"}'
UPDATE='{"name":"gate-renamed","description":"","priceCents":2}'

echo "1. docker compose up (fresh volumes; host ports $POSTGRES_HOST_PORT/$REDIS_HOST_PORT)..."
"${COMPOSE[@]}" down -v >/dev/null 2>&1 || true
"${COMPOSE[@]}" up -d --wait --wait-timeout 90
ok "postgres/redis healthy"

echo
echo "2. Starting catalog-service (sbt run, OPERATOR_TOKEN overridden)..."
OPERATOR_TOKEN="$TOKEN" POSTGRES_PORT="$POSTGRES_HOST_PORT" REDIS_URI="redis://localhost:$REDIS_HOST_PORT" \
  sbt run </dev/null >"$LOG" 2>&1 &
SBT_PID=$!
wait_ready
ok "ready on :8080"

echo
echo "3. Writes without a valid token are 401 and change nothing"
r="$(req POST /catalogs "$GOOD" "$BODY")"
[ "$(status_of "$r")" = "201" ] || fail "seed POST with token: $(status_of "$r")"
ID="$(body_of "$r" | json 'd["id"]')"
for auth in "" "Bearer dev-operator-token" "Basic $TOKEN" "Bearer wrong"; do
  label="${auth:-no header}"
  for call in "POST /catalogs" "PATCH /catalogs/$ID" "PUT /catalogs/$ID" "DELETE /catalogs/$ID"; do
    read -r method path <<<"$call"
    body=""
    case "$method" in POST) body='{"name":"x","description":"","priceCents":1,"sku":"gate-2"}' ;; PATCH | PUT) body="$UPDATE" ;; esac
    r="$(req "$method" "$path" "$auth" "$body")"
    [ "$(status_of "$r")" = "401" ] && [ "$(body_of "$r" | json 'd["error"]')" = "Invalid operator token" ] \
      || fail "$method with $label: $(status_of "$r") $(body_of "$r")"
  done
  ok "POST/PATCH/PUT/DELETE with $label -> 401"
done
r="$(req GET "/catalogs?status=all" "")"
[ "$(body_of "$r" | json '[(x["sku"], x["name"]) for x in d]')" = "[('gate-1', 'gate')]" ] \
  || fail "state changed: $(body_of "$r")"
ok "nothing changed"
r="$(req POST /catalogs "" '{"name":"","description":"","priceCents":-1,"sku":""}')"
[ "$(status_of "$r")" = "401" ] || fail "invalid body without token: $(status_of "$r")"
ok "401 before 400"

echo
echo "4. Writes with the token succeed; reads need none"
[ "$(status_of "$(req GET "/catalogs/$ID" "")")" = "200" ] || fail "GET by id"
[ "$(status_of "$(req GET /catalogs "")")" = "200" ] || fail "GET list"
ok "GETs open"
[ "$(status_of "$(req PATCH "/catalogs/$ID" "$GOOD" "$UPDATE")")" = "200" ] || fail "PATCH with token"
[ "$(status_of "$(req PUT "/catalogs/$ID" "$GOOD" "$UPDATE")")" = "200" ] || fail "PUT with token"
[ "$(status_of "$(req DELETE "/catalogs/$ID" "$GOOD")")" = "204" ] || fail "DELETE with token"
ok "PATCH 200, PUT 200, DELETE 204 with the token"

echo
echo "5. CORS and logging"
allow="$(curl -s -D - -o /dev/null -X OPTIONS "$BASE/catalogs" \
  -H 'Origin: http://localhost:5173' -H 'Access-Control-Request-Method: PATCH' \
  -H 'Access-Control-Request-Headers: authorization, content-type' \
  | tr -d '\r' | awk -F': ' 'tolower($1)=="access-control-allow-headers"{print tolower($2)}')"
grep -q authorization <<<"$allow" || fail "preflight Allow-Headers: '$allow'"
ok "preflight allows Authorization"
grep -q "Operator token rejected" "$LOG" || fail "no rejection WARN in log"
! grep -q "$TOKEN" "$LOG" || fail "token appears in the log"
ok "rejections logged, token never logged"

echo
echo "All checks passed."
