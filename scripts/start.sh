#!/usr/bin/env bash
# Starts the local FHIR stack, waits until it is healthy, and loads the synthetic data.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
docker compose -f "$root/infra/compose.yaml" up --detach --wait --wait-timeout 180
"$root/scripts/seed.sh"
echo "FHIR server ready: http://127.0.0.1:${FHIR_PORT:-8090}/fhir"
