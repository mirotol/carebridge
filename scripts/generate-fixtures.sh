#!/usr/bin/env bash
# Regenerates fixtures/synthea. Only needed when the dataset itself should change:
# the output is committed, so normal development never runs this.
# Requires: Java 17+, jq, curl, shasum.
set -euo pipefail

SYNTHEA_VERSION=4.0.0
SYNTHEA_SHA256=ed43c20ad40ba5c3bc724503a5af032715fe3c491620b766148e7c2361e6ecc1
SEED=20261219
AS_OF=20261201
POPULATION=8

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
jar="$root/.cache/synthea-$SYNTHEA_VERSION.jar"
out="$root/fixtures/synthea"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

mkdir -p "$root/.cache" "$out"
if [[ ! -f "$jar" ]]; then
  curl -fsSL -o "$jar.part" \
    "https://github.com/synthetichealth/synthea/releases/download/v$SYNTHEA_VERSION/synthea-with-dependencies.jar"
  mv "$jar.part" "$jar"
fi
echo "$SYNTHEA_SHA256  $jar" | shasum -a 256 -c - >/dev/null

# Seeds, dates and time zone are all fixed. Without the time zone, Synthea writes
# timestamps in the zone of whichever machine runs it.
(cd "$work" && java -Duser.timezone=America/New_York -jar "$jar" \
  -s "$SEED" -cs "$SEED" -r "$AS_OF" -e "$AS_OF" -p "$POPULATION" \
  --exporter.baseDirectory=./output/ \
  --exporter.pretty_print=false \
  --exporter.years_of_history=2 \
  --exporter.fhir.included_resources=Patient,Encounter,Observation,DiagnosticReport,Condition \
  "New York" "New York" >synthea.log 2>&1) || { cat "$work/synthea.log" >&2; exit 1; }

# Synthea writes "POST Patient", which creates a new copy on every load. "PUT Patient/<id>"
# creates it once and then updates it, so seeding can be repeated safely.
to_put='.type = "transaction"
  | .entry |= map(.request = {method: "PUT", url: "\(.resource.resourceType)/\(.resource.id)"})'

rm -f "$out"/*.json
# The numeric prefix is the load order: patients refer to practitioners, who refer to organizations.
jq -c "$to_put" "$work"/output/fhir/hospitalInformation*.json > "$out/00-organizations.json"
jq -c "$to_put" "$work"/output/fhir/practitionerInformation*.json > "$out/10-practitioners.json"
for file in "$work"/output/fhir/*.json; do
  case "$(basename "$file")" in hospitalInformation*|practitionerInformation*) continue ;; esac
  id="$(jq -r '.entry[] | select(.resource.resourceType == "Patient") | .resource.id' "$file")"
  jq -c "$to_put" "$file" > "$out/20-patient-$id.json"
done
bundles=("$out"/*.json)
echo "Wrote ${#bundles[@]} bundles to fixtures/synthea"
