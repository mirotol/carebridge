#!/usr/bin/env bash
# Starts the local FHIR stack, waits until it is healthy, and loads the synthetic data.
#
# With --app it also builds and starts CareBridge itself in a container, so that only Docker is needed. Without it,
# run CareBridge with ./gradlew bootRun in backend/, as for development.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
compose=(docker compose -f "$root/infra/compose.yaml")

case "${1:-}" in
  "") "${compose[@]}" up --detach --wait --wait-timeout 180 ;;
  --app)
    # --build makes the image again from this checkout. Docker reuses the steps whose files have not changed.
    "${compose[@]}" --profile app up --detach --build --wait --wait-timeout 300 ;;
  *)
    echo "Usage: $0 [--app]" >&2
    exit 2 ;;
esac

"$root/scripts/seed.sh"
echo "FHIR server ready: http://127.0.0.1:${FHIR_PORT:-8090}/fhir"
if [[ "${1:-}" == --app ]]; then
  echo "CareBridge ready: http://127.0.0.1:${APP_PORT:-8080}"
fi
