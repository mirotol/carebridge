#!/usr/bin/env bash
# Loads fixtures/synthea into the local FHIR server. Safe to run repeatedly.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
base="${FHIR_BASE_URL:-http://127.0.0.1:${FHIR_PORT:-8090}/fhir}"
response="$(mktemp)"
trap 'rm -f "$response"' EXIT

for bundle in "$root"/fixtures/synthea/*.json; do
  status="$(curl -sS -o "$response" -w '%{http_code}' --max-time 120 \
    -H 'Content-Type: application/fhir+json' -H 'Prefer: return=minimal' \
    --data-binary "@$bundle" "$base")"
  if [[ "$status" != 200 ]]; then
    echo "Loading $(basename "$bundle") failed with HTTP $status:" >&2
    head -c 2000 "$response" >&2
    exit 1
  fi
  echo "loaded $(basename "$bundle")"
done
