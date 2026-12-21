#!/usr/bin/env bash
# Prepares the guided demo in docs/demo-walkthrough.md. Run it from anywhere, while CareBridge is running.
#
# It sends the story of one invented patient over HTTP, with a sender token that lives only for this run: an
# admission, lab results, a new surname, and an update with another birth date, which is rejected until a supervisor
# approves it. Every run uses a new record number, visit, order and control IDs, so that it can run again and starts
# from a new patient. Earlier demo patients stay.
#
# Then it creates the users demo-operator and demo-supervisor, or gives them new passwords and enables them again, and
# prints those passwords once, at the end. They are never written to a file.
#
# CAREBRIDGE_URL says where CareBridge listens, http://127.0.0.1:8080 if not set. The users and the token go to the
# database in APP_DB_URL, like CareBridge's own, through scripts/users.sh and scripts/senders.sh.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
base="${CAREBRIDGE_URL:-http://127.0.0.1:8080}"
operator=demo-operator
supervisor=demo-supervisor
# The same for every number of this run. Two runs in the same second would get each other's answers.
run="$(date -u +%Y%m%d%H%M%S)"
record_number="DEMO$run"
sender="demo-sender-$run"
sender_header="$(mktemp)"
sender_created=""

# Revokes the token and deletes the file with it, also when the script fails or is stopped.
revoke_sender() {
  if [[ -n "$sender_created" ]]; then
    if "$root/scripts/senders.sh" revoke "$sender" >/dev/null; then
      sender_created=""
      echo "Revoked the sender token $sender."
    else
      echo "Could not revoke the sender token $sender. Revoke it with: ./scripts/senders.sh revoke $sender" >&2
    fi
  fi
  rm -f "$sender_header" "$sender_header.err"
}
trap revoke_sender EXIT
trap 'exit 130' INT TERM

if [[ "$(curl -s -o /dev/null -w '%{http_code}' "$base/api/session" || true)" != 401 ]]; then
  echo "CareBridge does not answer at $base. Start the stack and CareBridge first, as the README says." >&2
  exit 1
fi

# 24 letters and digits from the system's random generator: about 140 bits, and easy to type into the login form.
new_password() {
  head -c 48 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | cut -c 1-24
}

users() {
  "$root/scripts/users.sh" "$@" --password-stdin
}

# The password goes to standard input from printf, a builtin, so it is in no argument list.
prepare_user() {
  local name="$1" role="$2" password="$3" output
  if output="$(printf '%s\n' "$password" | users create "$name" "$role" 2>&1)"; then
    echo "Created $name ($role)."
    return
  fi
  if [[ "$output" != *"There is already a user named"* ]]; then
    echo "$output" >&2
    return 1
  fi
  printf '%s\n' "$password" | users password "$name" >/dev/null
  users enable "$name" </dev/null >/dev/null
  echo "Gave $name a new password, and enabled them."
}

# What the command says on standard error is for a person who gives the token to a sender. Here it is shown only if
# the command fails.
if ! "$root/scripts/senders.sh" create "$sender" hospital-a hospital-a-lab 2>"$sender_header.err" |
  sed 's/^/Authorization: Bearer /' >"$sender_header"; then
  cat "$sender_header.err" >&2
  exit 1
fi
sender_created=yes
echo "Created the sender token $sender for this run. It is kept only in a temporary file that only you can read."

# A fixture, with this run's numbers in place of its record number, visit, order and control ID. The fixtures keep
# their segments on one line, separated by carriage returns, so each substitution is once per message (or g).
story() {
  sed -e "s/||12345^/||$record_number^/" \
    -e "s/|V9001^/|DV$run^/" \
    -e "s/L26-1001^/DO$run^/g" \
    -e "s/|MSG0000\([0-9]\)|/|D$run-A\1|/" \
    -e "s/|LAB0000\([0-9]\)|/|D$run-L\1|/" \
    "$root/fixtures/hl7/$1"
}

# Sends a message and prints the answer: the HTTP status, CareBridge's status and where to see it. Never the body,
# so no patient data, and never the token.
send() {
  local label="$1" fixture="$2" expected="$3" answer code status id
  answer="$(story "$fixture" | curl -s -w '\n%{http_code}' -H @"$sender_header" \
    -H 'Content-Type: application/hl7-v2' --data-binary @- "$base/api/messages/hl7")"
  code="${answer##*$'\n'}"
  status="$(grep -o '"status":"[A-Z_]*"' <<<"$answer" | head -1 | cut -d'"' -f4 || true)"
  id="$(grep -o '"id":"[0-9a-f-]*"' <<<"$answer" | head -1 | cut -d'"' -f4 || true)"
  printf '  %-38s %s %-10s %s\n' "$label" "$code" "$status" "$base/messages/$id"
  if [[ "$code" != "$expected" ]]; then
    echo "Expected $expected. Open the message in the UI to see why, then run the script again." >&2
    exit 1
  fi
  last_id="$id"
}

echo
echo "Sending the story of an invented patient with the record number $record_number:"
send "Admission (A01)" adt-a01-admission.hl7 201
send "Lab results (R01)" oru-r01-electrolytes.hl7 201
send "New surname (A08)" adt-a08-new-name.hl7 201
send "Another birth date (A08)" adt-a08-corrected-birth-date.hl7 422
rejected_id="$last_id"

without_token="$(story adt-a01-admission.hl7 | curl -s -o /dev/null -w '%{http_code}' \
  -H 'Content-Type: application/hl7-v2' --data-binary @- "$base/api/messages/hl7")"
printf '  %-38s %s, not stored\n' "The admission again, without a token" "$without_token"

revoke_sender

# The users come last, so that a run that fails before leaves their passwords as they were.
echo
echo "Preparing the demo users. Each command starts CareBridge's jar, which takes a few seconds."
# A user who was made earlier with the other role would spoil the tour, and the script cannot change a role.
roles="$(users list </dev/null)"
for expected in "$operator OPERATOR" "$supervisor SUPERVISOR"; do
  if awk -v name="${expected% *}" -v role="${expected#* }" '$1 == name && $2 != role { found = 1 } END { exit !found }' \
    <<<"$roles"; then
    echo "${expected% *} exists with another role than ${expected#* }. Nothing was changed. Disable that user, and" \
      "change the name in this script." >&2
    exit 1
  fi
done
operator_password="$(new_password)"
supervisor_password="$(new_password)"
prepare_user "$operator" OPERATOR "$operator_password"
prepare_user "$supervisor" SUPERVISOR "$supervisor_password"

cat <<EOF

The demo is ready. Open $base and follow docs/demo-walkthrough.md.
The update that waits for a supervisor: $base/messages/$rejected_id

  Role         User name          Password
  OPERATOR     $operator      $operator_password
  SUPERVISOR   $supervisor    $supervisor_password

These passwords are shown only now and are stored nowhere. Run the script again for new ones.
When you are done:  ./scripts/users.sh disable $operator  and  ./scripts/users.sh disable $supervisor
EOF
