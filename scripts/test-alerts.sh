#!/usr/bin/env bash
# Checks the alert rules in infra/monitoring and runs their tests, with the tool that comes with Prometheus. Needs
# Docker only, and none of the servers.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# The same version as in the stack.
image="$(sed -n 's/^ *image: \(prom\/prometheus:.*\)$/\1/p' "$root/infra/compose.yaml")"

promtool() {
  docker run --rm --volume "$root/infra/monitoring:/rules:ro" --workdir /rules --entrypoint promtool "$image" "$@"
}

promtool check config prometheus.yaml
promtool test rules alerts.test.yaml
