#!/usr/bin/env bash
# Creates and changes the users who may log in to CareBridge. Run it without arguments for help.
#
# It asks for passwords without showing them. A password is never an argument or an environment variable, because
# those end up in the shell history and can be seen by other programs. Scripts can add --password-stdin and give
# the password as one line of standard input.
#
# It uses the database in APP_DB_URL, like CareBridge itself, which need not be running.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
jar="$root/backend/build/libs/carebridge-backend-0.1.0-SNAPSHOT.jar"

if [[ ! -f "$jar" ]]; then
  echo "Building CareBridge first. This needs Node, like ./gradlew bootRun." >&2
  (cd "$root/backend" && ./gradlew --quiet bootJar)
fi

exec java -jar "$jar" users "$@"
