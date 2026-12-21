#!/usr/bin/env bash
# Creates, lists and revokes the tokens that let a sending system post HL7 over HTTP. Run it without arguments for
# help.
#
# "create" prints the new token alone on standard output, once, so that it can go straight into a variable or a
# file without being typed or shown:  token="$(scripts/senders.sh create hospital-a-engine hospital-a)"
# CareBridge keeps only a hash of it.
#
# It uses the database in APP_DB_URL, like CareBridge itself, which need not be running.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
jar="$root/backend/build/libs/carebridge-backend-0.1.0-SNAPSHOT.jar"

if [[ ! -f "$jar" ]]; then
  echo "Building CareBridge first. This needs Node, like ./gradlew bootRun." >&2
  (cd "$root/backend" && ./gradlew --quiet bootJar >&2)
fi

exec java -jar "$jar" senders "$@"
