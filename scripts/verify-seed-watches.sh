#!/usr/bin/env bash
# SPDX-License-Identifier: MIT

set -euo pipefail

# Verifies scripts/watches.json, the demo catalogue seed data read by
# seed-watches.sh (track seed-copy-media_20261209, gluon ADM-13). Offline:
# no services needed.
#
# Checks: 100 entries with exactly the seed keys; unique well-formed SKUs;
# fields valid under catalog-service's CatalogRules (https imageUrl <= 2048,
# non-blank imageAlt <= 300); a 25-100 word longDescription; Unsplash photos
# assigned round-robin (60 distinct, entry i reuses entry i-60). If gshop's
# watchImages.ts is still present, also checks SKU order and photo ids match
# it exactly; once ADM-19 removes that file the cross-check is skipped.
#
# Usage: ./scripts/verify-seed-watches.sh
# Env:   WATCH_IMAGES_TS (default ../../frontends/gshop/src/data/watchImages.ts)

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WATCHES_JSON="${ROOT_DIR}/scripts/watches.json"
WATCH_IMAGES_TS="${WATCH_IMAGES_TS:-${ROOT_DIR}/../../frontends/gshop/src/data/watchImages.ts}"

if [ ! -f "$WATCHES_JSON" ]; then
  echo "FAIL: ${WATCHES_JSON} not found" >&2
  exit 1
fi

python3 -I - "$WATCHES_JSON" "$WATCH_IMAGES_TS" <<'PY'
import json
import os
import re
import sys

watches_path, images_ts_path = sys.argv[1], sys.argv[2]

KEYS = {"name", "description", "priceCents", "sku", "longDescription", "imageUrl", "imageAlt"}
SKU_RE = re.compile(r"^watch-[a-z0-9-]+$")
URL_RE = re.compile(r"^https://images\.unsplash\.com/photo-(\d+-[0-9a-f]+)$")
EXPECTED_COUNT = 100
PHOTO_COUNT = 60

failures = []


def fail(msg):
    failures.append(msg)
    print(f"FAIL: {msg}", file=sys.stderr)


with open(watches_path) as f:
    watches = json.load(f)

if not isinstance(watches, list):
    fail("watches.json is not a JSON array")
    sys.exit(1)

if len(watches) != EXPECTED_COUNT:
    fail(f"expected {EXPECTED_COUNT} entries, got {len(watches)}")

seen_skus = set()
for i, w in enumerate(watches):
    if not isinstance(w, dict):
        fail(f"[{i}] not an object")
        continue
    label = f"[{i}] {w.get('sku', '?')}"
    keys = set(w)
    if keys != KEYS:
        fail(f"{label}: keys missing {sorted(KEYS - keys)} extra {sorted(keys - KEYS)}")
        continue

    sku, name = w["sku"], w["name"]
    if not isinstance(sku, str) or not SKU_RE.match(sku):
        fail(f"{label}: malformed sku")
    elif sku in seen_skus:
        fail(f"{label}: duplicate sku")
    seen_skus.add(sku)

    if not isinstance(name, str) or not name.strip():
        fail(f"{label}: blank name")
    if not isinstance(w["description"], str):
        fail(f"{label}: description not a string")
    price = w["priceCents"]
    if not isinstance(price, int) or isinstance(price, bool) or price < 0:
        fail(f"{label}: priceCents must be an int >= 0")

    url = w["imageUrl"]
    if not isinstance(url, str) or not URL_RE.match(url) or len(url) > 2048:
        fail(f"{label}: imageUrl not a canonical https Unsplash photo URL <= 2048")

    alt = w["imageAlt"]
    if not isinstance(alt, str) or not alt.strip() or len(alt) > 300:
        fail(f"{label}: imageAlt must be non-blank and <= 300 chars")
    elif isinstance(name, str) and name not in alt:
        fail(f"{label}: imageAlt does not name the watch")

    long_desc = w["longDescription"]
    if not isinstance(long_desc, str) or not long_desc.strip():
        fail(f"{label}: blank longDescription")
    else:
        words = len(long_desc.split())
        if not 25 <= words <= 100:
            fail(f"{label}: longDescription has {words} words, want 25-100")

urls = [w.get("imageUrl") for w in watches if isinstance(w, dict)]
if len(urls) == len(watches):
    first = urls[:PHOTO_COUNT]
    if len(set(first)) != len(first):
        fail(f"first {PHOTO_COUNT} imageUrls are not distinct")
    for i in range(PHOTO_COUNT, len(urls)):
        if urls[i] != urls[i - PHOTO_COUNT]:
            fail(f"[{i}] imageUrl breaks round-robin (should equal entry {i - PHOTO_COUNT})")

if os.path.isfile(images_ts_path):
    with open(images_ts_path) as f:
        ts = f.read()

    def ts_array(const):
        m = re.search(rf"const {const}: string\[\] = \[(.*?)\];", ts, re.S)
        if not m:
            fail(f"could not parse {const} from {images_ts_path}")
            return []
        return re.findall(r"'([^']+)'", m.group(1))

    image_ids = ts_array("WATCH_IMAGE_IDS")
    sku_order = ts_array("SKU_ORDER")
    skus = [w.get("sku") for w in watches if isinstance(w, dict)]
    if sku_order and skus != sku_order:
        fail("SKU order differs from gshop watchImages.ts SKU_ORDER")
    if image_ids:
        for i, url in enumerate(urls):
            m = URL_RE.match(url or "")
            if m and m.group(1) != image_ids[i % len(image_ids)]:
                fail(f"[{i}] photo id {m.group(1)} != WATCH_IMAGE_IDS[{i % len(image_ids)}]")
    print(f"cross-check: matched against {images_ts_path}")
else:
    print(f"SKIP cross-check: {images_ts_path} not found")

if failures:
    print(f"{len(failures)} failure(s)", file=sys.stderr)
    sys.exit(1)
print(f"OK: {len(watches)} watches valid")
PY
