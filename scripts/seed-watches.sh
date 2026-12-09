#!/usr/bin/env bash
# SPDX-License-Identifier: MIT

set -euo pipefail

# Seeds catalog-service with the 100-watch demo catalogue from
# scripts/watches.json (tracks seed-watches_20261008, seed-copy-media_20261209
# / gluon ADM-13) via its public REST API. Each watch carries the short card
# tagline (`description`), the storefront overlay paragraph
# (`longDescription`) and an Unsplash photo (`imageUrl` + `imageAlt`). The
# photos are illustrative, not the named model: 60 photos are assigned
# round-robin across the 100 watches, and the alt text says so.
#
# Catalog, per watch, by SKU:
#   - missing          -> POST /catalogs with every field         (created)
#   - present but lacks longDescription or image
#                      -> PUT /catalogs/{id} filling only the absent fields,
#                         keeping everything already there        (backfilled)
#   - otherwise        -> left alone, so operator edits survive   (skipped)
#
# Also backfills inventory-service with a matching stock record
# (quantityAvailable: 10) for any SKU that doesn't have one yet - catalog
# and inventory are separate services/databases with no FK, so they drift
# out of sync on their own; this keeps them in sync from one source of truth
# (watches.json). Idempotent either way - safe to rerun.
#
# Assumes catalog-service and inventory-service are already running and
# reachable (OrbStack k8s, or local docker compose + sbt run) - this script
# does not start them. Check the data with ./scripts/verify-seed-watches.sh.
# Needs a catalog-service with the ADM-12 fields: one without them (the Rust
# port, until it catches up - see the track's contract-deltas.md) drops copy
# and media, so every rerun reports all 100 as backfilled again.
#
# Usage: ./scripts/seed-watches.sh
# Env:   CATALOG_SERVICE_URL (default http://localhost:8080)
#        INVENTORY_SERVICE_URL (default http://inventory-service.gluon-local.svc.cluster.local:8080)
#        OPERATOR_TOKEN (default dev-operator-token; catalogue writes need it)

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WATCHES_JSON="${ROOT_DIR}/scripts/watches.json"
BASE_URL="${CATALOG_SERVICE_URL:-http://localhost:8080}"
OPERATOR_TOKEN="${OPERATOR_TOKEN:-dev-operator-token}"
INVENTORY_BASE_URL="${INVENTORY_SERVICE_URL:-http://inventory-service.gluon-local.svc.cluster.local:8080}"
PAGE_SIZE=100

WORK_DIR="$(mktemp -d)"
trap 'rm -rf "$WORK_DIR"' EXIT
RESPONSE="${WORK_DIR}/response.json"

# Small JSON helpers over watches.json and API responses (python3 is the
# only dependency beyond bash/curl).
#   skus                     - one seed SKU per line, in file order
#   create <sku>             - POST body for that seed watch
#   backfill <sku> <file>    - PUT body filling the absent copy/media fields
#                              of the catalog entry in <file>; empty if none
#   field <file> <key>       - top-level string field of a JSON object
#   page-skus <file>         - "sku<TAB>id" per entry of a list page
seed_json() {
  python3 -I - "$WATCHES_JSON" "$@" <<'PY'
import json
import sys

watches_path, cmd, *args = sys.argv[1:]
with open(watches_path) as f:
    watches = {w["sku"]: w for w in json.load(f)}


def load(path):
    with open(path) as f:
        return json.load(f)


def absent(value):
    return value is None or (isinstance(value, str) and not value.strip())


if cmd == "skus":
    print("\n".join(watches))
elif cmd == "create":
    print(json.dumps(watches[args[0]]))
elif cmd == "backfill":
    seed, current = watches[args[0]], load(args[1])
    body = {k: current.get(k) for k in ("name", "description", "priceCents",
                                        "longDescription", "imageUrl", "imageAlt")}
    changed = False
    if absent(body["longDescription"]):
        body["longDescription"] = seed["longDescription"]
        changed = True
    if absent(body["imageUrl"]):
        body["imageUrl"], body["imageAlt"] = seed["imageUrl"], seed["imageAlt"]
        changed = True
    if changed:
        print(json.dumps({k: v for k, v in body.items() if v is not None}))
elif cmd == "field":
    print(load(args[0])[args[1]])
elif cmd == "page-skus":
    for entry in load(args[0]):
        print(f"{entry['sku']}\t{entry['id']}")
else:
    sys.exit(f"unknown command {cmd}")
PY
}

# "sku<TAB>id" for every catalog entry, retired ones included (gluon ADM-15),
# paging through GET /catalogs.
existing_catalog() {
  local offset=0 page_lines
  while :; do
    curl -sf -o "$RESPONSE" "${BASE_URL}/catalogs?status=all&limit=${PAGE_SIZE}&offset=${offset}" || {
      echo "FAILED: could not list ${BASE_URL}/catalogs (offset ${offset})" >&2
      return 1
    }
    page_lines="$(seed_json page-skus "$RESPONSE")"
    [ -z "$page_lines" ] && break
    printf '%s\n' "$page_lines"
    [ "$(wc -l <<<"$page_lines")" -lt "$PAGE_SIZE" ] && break
    offset=$((offset + PAGE_SIZE))
  done
}

existing_inventory_skus() {
  curl -sf "${INVENTORY_BASE_URL}/inventorys" \
    | python3 -I -c "import json,sys; print('\n'.join(i['sku'] for i in json.load(sys.stdin)))"
}

# Sends a JSON body; prints the HTTP status, response body lands in $RESPONSE.
# Any further args are extra curl args (e.g. a header).
send_json() {
  local method="$1" url="$2" body="$3"
  shift 3
  curl -s -o "$RESPONSE" -w '%{http_code}' -X "$method" "$url" \
    -H "Content-Type: application/json" "$@" -d "$body"
}

# Catalogue writes need the dev operator token (ADR 0024, gluon ADM-16).
send_catalog_json() {
  send_json "$@" -H "Authorization: Bearer ${OPERATOR_TOKEN}"
}

created=0
backfilled=0
skipped=0
failed=0

inventory_created=0
inventory_skipped=0
inventory_failed=0

SEED_SKUS="$(seed_json skus)"
EXISTING_CATALOG="$(existing_catalog)"

echo "Seeding luxury-watch catalog data into ${BASE_URL}..."
echo

while IFS= read -r sku; do
  catalog_id="$(awk -F'\t' -v s="$sku" '$1 == s { print $2; exit }' <<<"$EXISTING_CATALOG")"

  if [ -z "$catalog_id" ]; then
    http_status="$(send_catalog_json POST "${BASE_URL}/catalogs" "$(seed_json create "$sku")")"
    if [ "$http_status" = "201" ]; then
      echo "  CREATED: ${sku} -> $(seed_json field "$RESPONSE" id)"
      created=$((created + 1))
    else
      echo "  FAILED: ${sku} create (HTTP ${http_status})" >&2
      failed=$((failed + 1))
    fi
    continue
  fi

  current="${WORK_DIR}/current.json"
  if ! curl -sf -o "$current" "${BASE_URL}/catalogs/${catalog_id}"; then
    echo "  FAILED: ${sku} read ${catalog_id}" >&2
    failed=$((failed + 1))
    continue
  fi

  payload="$(seed_json backfill "$sku" "$current")"
  if [ -z "$payload" ]; then
    echo "  SKIP: ${sku} (already has copy and image)"
    skipped=$((skipped + 1))
    continue
  fi

  http_status="$(send_catalog_json PUT "${BASE_URL}/catalogs/${catalog_id}" "$payload")"
  if [ "$http_status" = "200" ]; then
    echo "  BACKFILLED: ${sku} -> ${catalog_id}"
    backfilled=$((backfilled + 1))
  else
    echo "  FAILED: ${sku} backfill (HTTP ${http_status})" >&2
    failed=$((failed + 1))
  fi
done <<<"$SEED_SKUS"

echo
echo "Summary: ${created} created, ${backfilled} backfilled, ${skipped} skipped, ${failed} failed."

echo
echo "Backfilling inventory stock (quantityAvailable: 10) at ${INVENTORY_BASE_URL}..."
echo

EXISTING_INVENTORY_SKUS="$(existing_inventory_skus)"

while IFS= read -r sku; do
  if grep -qxF "$sku" <<<"$EXISTING_INVENTORY_SKUS"; then
    echo "  SKIP: ${sku} (inventory already exists)"
    inventory_skipped=$((inventory_skipped + 1))
    continue
  fi

  inventory_payload="$(python3 -I -c "import json,sys; print(json.dumps({'sku': sys.argv[1], 'quantityAvailable': 10}))" "$sku")"
  inventory_http_status="$(send_json POST "${INVENTORY_BASE_URL}/inventorys" "$inventory_payload")"

  if [ "$inventory_http_status" = "201" ]; then
    echo "  CREATED: ${sku} -> $(seed_json field "$RESPONSE" id) (qty 10)"
    inventory_created=$((inventory_created + 1))
  else
    echo "  FAILED: ${sku} (HTTP ${inventory_http_status})" >&2
    inventory_failed=$((inventory_failed + 1))
  fi
done <<<"$SEED_SKUS"

echo
echo "Inventory summary: ${inventory_created} created, ${inventory_skipped} skipped, ${inventory_failed} failed."

if [ "$failed" -gt 0 ] || [ "$inventory_failed" -gt 0 ]; then
  exit 1
fi
