#!/usr/bin/env bash
# Runs a command of CareBridge's jar, such as "users" or "senders", for scripts/users.sh and scripts/senders.sh.
#
# If CareBridge runs in its container (./scripts/start.sh --app), the command runs there, with the container's
# database settings, so this computer needs no Java. Otherwise it runs the jar here, with the database in APP_DB_URL,
# and builds the jar first if there is none.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
jar="$root/backend/build/libs/carebridge-backend-0.1.0-SNAPSHOT.jar"
compose=(docker compose -f "$root/infra/compose.yaml" --profile app)

if command -v docker >/dev/null && [[ -n "$("${compose[@]}" ps --status running --quiet app 2>/dev/null)" ]]; then
  # The audit trail names the user who ran a command. In the container that would be its own user, so the command
  # gets the name of the user here, as when it runs on this computer.
  name="$(id -un)"
  if [[ -t 0 && -t 1 ]]; then
    # A terminal, so that a password can be asked for without showing it.
    exec "${compose[@]}" exec app java -Duser.name="$name" -jar /app/carebridge.jar "$@"
  fi
  # No terminal: standard input, output and error stay apart, as they are for the jar here.
  exec "${compose[@]}" exec -T app java -Duser.name="$name" -jar /app/carebridge.jar "$@"
fi

if [[ ! -f "$jar" ]]; then
  echo "Building CareBridge first. This needs Node, like ./gradlew bootRun." >&2
  (cd "$root/backend" && ./gradlew --quiet bootJar >&2)
fi

exec java -jar "$jar" "$@"
