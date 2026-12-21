#!/usr/bin/env bash
# Creates and changes the users who may log in to CareBridge. Run it without arguments for help.
#
# It asks for passwords without showing them. A password is never an argument or an environment variable, because
# those end up in the shell history and can be seen by other programs. Scripts can add --password-stdin and give
# the password as one line of standard input.
#
# It uses the database in APP_DB_URL, like CareBridge itself, which need not be running. If CareBridge runs in its
# container, the command runs there, with the container's database. See scripts/jar.sh.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
exec "$root/scripts/jar.sh" users "$@"
