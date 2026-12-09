#!/usr/bin/env bash
# SPDX-License-Identifier: MIT

set -euo pipefail

# Live check of seed-watches.sh (track seed-copy-media_20261209, gluon ADM-13)
# against a real sbt run instance on fresh Postgres + Redis, with a tiny
# in-process stub standing in for inventory-service:
#   1. 100 pre-ADM-12 rows (no copy/media), one with operator-written copy
#      -> seed backfills all 100, keeping the operator copy
#   2. rerun -> nothing created or backfilled, inventory all skipped
#   3. empty catalogue -> 100 created, every field equal to watches.json
#
# Requires: sbt, Docker, curl, python3, GITHUB_TOKEN/GITHUB_ACTOR set
# (purerestlib resolution).
#
# Usage: ./scripts/verify-seed-watches-live.sh

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

SBT_PID=""
STUB_PID=""
BASE="http://localhost:8080"
WORK_DIR="$(mktemp -d)"
LOG="${WORK_DIR}/sbt.log"
SEED_OUT="${WORK_DIR}/seed.out"
WATCHES_JSON="${ROOT_DIR}/scripts/watches.json"

POSTGRES_HOST_PORT="${CATALOG_VERIFY_POSTGRES_PORT:-55432}"
REDIS_HOST_PORT="${CATALOG_VERIFY_REDIS_PORT:-56379}"
INVENTORY_STUB_PORT="${CATALOG_VERIFY_INVENTORY_PORT:-58081}"
cat >"${WORK_DIR}/override.yml" <<YAML
services:
  postgres:
    ports: !override
      - "${POSTGRES_HOST_PORT}:5432"
  redis:
    ports: !override
      - "${REDIS_HOST_PORT}:6379"
YAML
COMPOSE=(docker compose -f docker-compose.yml -f "${WORK_DIR}/override.yml")

cleanup() {
  echo
  echo "Cleaning up..."
  if [ -n "$SBT_PID" ]; then
    pkill -9 -P "$SBT_PID" >/dev/null 2>&1 || true
    kill -9 "$SBT_PID" >/dev/null 2>&1 || true
  fi
  [ -n "$STUB_PID" ] && kill -9 "$STUB_PID" >/dev/null 2>&1 || true
  "${COMPOSE[@]}" down -v >/dev/null 2>&1 || true
  rm -rf "$WORK_DIR"
}
trap cleanup EXIT

fail() {
  echo "   FAIL: $*" >&2
  [ -f "$SEED_OUT" ] && tail -n 20 "$SEED_OUT" >&2
  exit 1
}
ok() { echo "   OK: $*"; }

# py <script> [args...] - runs a python snippet with BASE and WATCHES_JSON.
py() {
  local script="$1"
  shift
  python3 -I -c "$script" "$BASE" "$WATCHES_JSON" "$@"
}

PY_LIB='
import json, sys, urllib.request
base, watches_path = sys.argv[1], sys.argv[2]
watches = json.load(open(watches_path))
def call(method, path, body=None):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(base + path, data=data, method=method,
                                 headers={"Content-Type": "application/json",
                                          "Authorization": "Bearer dev-operator-token"})
    with urllib.request.urlopen(req) as r:
        raw = r.read()
        return json.loads(raw) if raw else None
def catalog():
    out, offset = [], 0
    while True:
        page = call("GET", f"/catalogs?status=all&limit=100&offset={offset}")
        out += page
        if len(page) < 100:
            return out
        offset += 100
'

run_seed() {
  CATALOG_SERVICE_URL="$BASE" INVENTORY_SERVICE_URL="http://localhost:${INVENTORY_STUB_PORT}" \
    ./scripts/seed-watches.sh >"$SEED_OUT" 2>&1 || fail "seed-watches.sh exited non-zero"
}
expect_summary() {
  grep -qxF "$1" "$SEED_OUT" || fail "expected summary '$1'"
  ok "$1"
}

wait_ready() {
  for _ in $(seq 1 120); do
    [ "$(curl -s -o /dev/null -w '%{http_code}' "$BASE/health" || true)" = "200" ] && return 0
    sleep 1
  done
  fail "catalog-service did not become ready in time (see $LOG)"
}

echo "1. docker compose up (fresh volumes) + inventory stub on :${INVENTORY_STUB_PORT}..."
"${COMPOSE[@]}" down -v >/dev/null 2>&1 || true
"${COMPOSE[@]}" up -d --wait --wait-timeout 90
cat >"${WORK_DIR}/inventory_stub.py" <<'PY'
import json, sys, uuid
from http.server import BaseHTTPRequestHandler, HTTPServer

items = []

class Handler(BaseHTTPRequestHandler):
    def _send(self, status, body):
        raw = json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def do_GET(self):
        self._send(200, items)

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        item = {"id": str(uuid.uuid4()), **body}
        items.append(item)
        self._send(201, item)

    def log_message(self, *args):
        pass

HTTPServer(("127.0.0.1", int(sys.argv[1])), Handler).serve_forever()
PY
python3 -I "${WORK_DIR}/inventory_stub.py" "$INVENTORY_STUB_PORT" &
STUB_PID=$!
ok "postgres/redis healthy, stub started"

echo
echo "2. Starting catalog-service (sbt run)..."
POSTGRES_PORT="$POSTGRES_HOST_PORT" REDIS_URI="redis://localhost:$REDIS_HOST_PORT" \
  sbt run </dev/null >"$LOG" 2>&1 &
SBT_PID=$!
wait_ready
ok "ready on :8080"

echo
echo "3. Backfill of pre-ADM-12 rows"
py "$PY_LIB"'
for w in watches:
    call("POST", "/catalogs", {k: w[k] for k in ("name", "description", "priceCents", "sku")})
sub = next(c for c in catalog() if c["sku"] == "watch-rolex-submariner")
call("PUT", "/catalogs/" + sub["id"], {"name": sub["name"], "description": sub["description"],
     "priceCents": sub["priceCents"], "longDescription": "Operator copy."})
' || fail "creating pre-ADM-12 rows"
ok "100 rows without copy/media; submariner has operator copy"

run_seed
expect_summary "Summary: 0 created, 100 backfilled, 0 skipped, 0 failed."
expect_summary "Inventory summary: 100 created, 0 skipped, 0 failed."

py "$PY_LIB"'
seed = {w["sku"]: w for w in watches}
bad = []
for c in catalog():
    d, w = call("GET", "/catalogs/" + c["id"]), seed[c["sku"]]
    want_long = "Operator copy." if c["sku"] == "watch-rolex-submariner" else w["longDescription"]
    got = (d.get("longDescription"), d.get("imageUrl"), d.get("imageAlt"), d["name"], d["priceCents"])
    want = (want_long, w["imageUrl"], w["imageAlt"], w["name"], w["priceCents"])
    if got != want:
        bad.append(c["sku"])
sys.exit("mismatch: " + ", ".join(bad) if bad else 0)
' || fail "backfilled rows differ from watches.json"
ok "every row has seed copy/media; operator copy kept"

echo
echo "4. Rerun is a no-op (one watch retired: still found, not re-created)"
py "$PY_LIB"'
c = next(c for c in catalog() if c["sku"] == "watch-omega-speedmaster")
d = call("GET", "/catalogs/" + c["id"])
call("PUT", "/catalogs/" + c["id"], {k: d[k] for k in ("name", "description", "priceCents",
     "longDescription", "imageUrl", "imageAlt")} | {"status": "retired"})
' || fail "retiring a watch"
run_seed
expect_summary "Summary: 0 created, 0 backfilled, 100 skipped, 0 failed."
expect_summary "Inventory summary: 0 created, 100 skipped, 0 failed."

echo
echo "5. Fresh create"
py "$PY_LIB"'
for c in catalog():
    call("DELETE", "/catalogs/" + c["id"])
assert catalog() == [], "catalogue not empty"
' || fail "emptying catalogue"
ok "catalogue emptied"

run_seed
expect_summary "Summary: 100 created, 0 backfilled, 0 skipped, 0 failed."

py "$PY_LIB"'
seed = {w["sku"]: w for w in watches}
rows = catalog()
assert len(rows) == 100, f"{len(rows)} rows"
bad = []
for c in rows:
    d = call("GET", "/catalogs/" + c["id"])
    if {k: d.get(k) for k in seed[c["sku"]]} != seed[c["sku"]]:
        bad.append(c["sku"])
sys.exit("mismatch: " + ", ".join(bad) if bad else 0)
' || fail "created rows differ from watches.json"
ok "100 rows equal watches.json field for field"

echo
echo "All seed-watches live checks passed."
