# Walkthrough: a guided demo

This shows the secured CareBridge in about ten minutes. An operator sees what happened to the messages, but no patient
data. A supervisor sees the patient, approves an update that CareBridge has rejected, and finds all of it in the audit
trail. A system without a sender token cannot send at all.

Start the stack and CareBridge [as the README describes](../README.md#run-it), and leave CareBridge running. The
quickest way needs only Docker: `./scripts/start.sh --app`. You need no user of your own: the demo makes two. Run the
commands from the repository root.

## 1. Prepare the demo

```bash
./scripts/demo.sh
```

It takes about ten seconds, longer if the jar has not been built yet. With CareBridge in its container, it runs the
commands there and needs no Java. The script:

- creates a sender token for `hospital-a` and `hospital-a-lab`, keeps it in a temporary file that only you can read,
  and revokes it and deletes the file at the end, also if something fails;
- sends four messages about one invented patient, Ada Example, with a new record number for each run: her admission,
  her lab results, her new surname, and an update with another birth date;
- sends the admission once more without a token;
- creates the users `demo-operator` (`OPERATOR`) and `demo-supervisor` (`SUPERVISOR`), or, if they exist from an
  earlier run, gives them new passwords and enables them again.

The output looks like this. The numbers are those of the run, and the passwords are new each time:

```text
Created the sender token demo-sender-20261221160430 for this run. It is kept only in a temporary file that only you can read.

Sending the story of an invented patient with the record number DEMO20261221160430:
  Admission (A01)                        201 SUCCEEDED  http://127.0.0.1:8080/messages/a7fb0d87-…
  Lab results (R01)                      201 SUCCEEDED  http://127.0.0.1:8080/messages/51f8ff9e-…
  New surname (A08)                      201 SUCCEEDED  http://127.0.0.1:8080/messages/9447ea6c-…
  Another birth date (A08)               422 REJECTED   http://127.0.0.1:8080/messages/46e4e622-…
  The admission again, without a token   401, not stored
Revoked the sender token demo-sender-20261221160430.

Preparing the demo users. Each command starts CareBridge's jar, which takes a few seconds.
Created demo-operator (OPERATOR).
Created demo-supervisor (SUPERVISOR).

The demo is ready. Open http://127.0.0.1:8080 and follow docs/demo-walkthrough.md.
The update that waits for a supervisor: http://127.0.0.1:8080/messages/46e4e622-…

  Role         User name          Password
  OPERATOR     demo-operator      <24 letters and digits>
  SUPERVISOR   demo-supervisor    <24 letters and digits>
```

The passwords are shown only here, and are stored nowhere. Keep the terminal open until the end of the tour. If you
lose them, run the script again: it gives both users new passwords and sends the story again, for a new patient.

The last update is rejected because it has another birth date than the patient that CareBridge knows by the record
number. That can be a correction, or a message about somebody else ([ADR
23](adr/0023-let-a-supervisor-approve-another-birth-date.md)).

## 2. The operator

Open <http://127.0.0.1:8080> and log in as `demo-operator`.

The **Overview** says whether everything works: which hospital systems send, and whether messages are stuck. Then
choose **Messages**. It lists the four messages of the story, newest first. The update with the other birth date is
**Rejected**, and its first problem is `PID-7` with *The patient with this medical record number has another birth
date*. Open it. The page shows the time, type, source, the sender token that sent it and the problem, but no patient:

> The patient of this message and the original text are shown only to supervisors. The problems above name the fields
> without their contents.

The menu has no **Patients** and no **Audit trail**. Type <http://127.0.0.1:8080/patients> into the address bar, and
the page says **For supervisors only**. The UI only hides what CareBridge refuses anyway: the API answers `403` to an
operator who asks for a patient or an original message, also with a valid session.

Choose **Log out**.

## 3. The supervisor

Log in as `demo-supervisor`, and open the rejected update again, from the list or with the address that the script
printed. A supervisor sees more:

- **Show original** shows the message as the hospital sent it. `PID-7` has `19700715`.
- **Find patient** shows the patient whom the FHIR server knows by the record number: **Ada M Married**, born
  **17 May 1970**. The name is from the update with the new surname, which was written.
- The patient's name opens her page: her address, three ways to reach her at home and one at work, the visit from the
  admission, and under **Lab results** an electrolytes panel
  with potassium at **5.30 mmol/L**, **High**.

Go back to the message. The section **Another birth date** explains the choice. Choose **Approve the new birth
date…**, and CareBridge asks once more:

![The rejected update, seen by a supervisor. The section "Another birth date" says that the update will replace the patient's birth date on the FHIR server, and that the approval is recorded in the audit trail. Below are the buttons "Approve and write the update" and "Cancel".](images/approve-birth-date.jpg)

Choose **Approve and write the update**. The message is now **Succeeded**, with *Approved. The update has been written
to the FHIR server.* Under **Attempts**, the new attempt says *demo-supervisor approved another birth date for this
attempt*, above the rejected one. Open the patient again: she was born on **15 Jul 1970**.

The approval counts for this one attempt. A second approval of the same message is refused, because it is no longer
rejected.

## 4. The audit trail

Choose **Audit trail**. The newest entries are at the top. From the bottom of the demo upwards you find:

| What | Who | Concerns |
|---|---|---|
| Created a sender token | your name on the server's command line | `demo-sender-…`, for hospital-a, hospital-a-lab |
| Message refused | Unknown | *Came with no sender token* |
| Revoked a sender token | your name on the server's command line | `demo-sender-…` |
| Created a user, or Changed a password and Enabled a user | your name on the server's command line | `demo-operator`, `demo-supervisor` |
| Logged in, Logged out | demo-operator | |
| Logged in | demo-supervisor | |
| Viewed an original message | demo-supervisor | the message |
| Looked up the patient of a message | demo-supervisor | the message; *Found 1 patient* |
| Viewed a patient, Viewed lab results | demo-supervisor | the patient, by the FHIR server's ID |
| Approved another birth date | demo-supervisor | the message and the patient |
| Read the audit trail | demo-supervisor | |

No entry holds a patient's name, a record number, a birth date, a password or a token. Under **What**, choose **Approved another
birth date** and **Filter** to see only approvals.

The operator's refused requests from step 2 are not there: the trail records refused senders, but not a user who gets
`403`. The page cannot change or remove an entry, and the database refuses `UPDATE` and `DELETE` on them, although
whoever owns the database can still turn that off ([ADR 22](adr/0022-keep-an-append-only-audit-trail.md)).

## 5. Sending without a token

The script has already tried it. To see the answer yourself:

```bash
curl -i http://127.0.0.1:8080/api/messages/hl7 \
  -H 'Content-Type: application/hl7-v2' \
  --data-binary @fixtures/hl7/adt-a01-admission.hl7
```

The answer is `401`, with `WWW-Authenticate: Bearer realm="CareBridge"`:

```json
{"detail":"Sending messages needs a sender token, in the header Authorization: Bearer <token>","status":401,"title":"Unauthorized"}
```

The message is not stored, and the audit trail has one more **Message refused**. Being logged in does not help: only a
token lets a system send ([ADR 21](adr/0021-give-each-sender-a-token.md)). The demo token was revoked at the end of the
script, so it gets `401` too.

## 6. Clean up

Disable both demo users, so that no account stays that nobody uses:

```bash
./scripts/users.sh disable demo-operator
./scripts/users.sh disable demo-supervisor
```

A session that is still open lasts until it ends; restart CareBridge to end it at once, in its container with
`docker compose -f infra/compose.yaml --profile app restart app`. Running `./scripts/demo.sh`
again enables the users with new passwords.

The demo token is already revoked. The messages stay in CareBridge's database, and the patients, visits and lab
results on the FHIR server; the README says how to [start again with an empty message
database](../README.md#look-at-the-result). The audit trail keeps its entries for ever.

## What this does not show

- Sending over MLLP. It needs no token yet, so anybody who can reach port 2575 can send. The [engine
  walkthrough](engine-walkthrough.md) shows MLLP.
- Retry after an outage, and corrected lab results: see the [outage](outage-walkthrough.md) and
  [correction](correction-walkthrough.md) walkthroughs.
- Two records of one person that are merged: see the [merge walkthrough](merge-walkthrough.md).
- What the [README's security limits](../README.md#security-limits) list: no TLS, no limit on password attempts, one
  factor, sessions in memory.
