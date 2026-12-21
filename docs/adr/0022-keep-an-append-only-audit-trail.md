# 22. Keep an audit trail that can only be added to

Accepted, December 2026

## Context

Since [ADR 20](0020-log-in-with-a-session-and-two-roles.md), people log in, and since [ADR
21](0021-give-each-sender-a-token.md), sending systems have tokens. CareBridge knows who is acting, but it kept no
record of it. A supervisor can read every patient, and nobody could tell later who looked at whom, who pressed **Try
again now**, who created a user or which token sent a message.

Such a record is only useful if it holds nothing that it must not hold, and if nobody can quietly change it. The
[OWASP Logging Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/Logging_Cheat_Sheet.html#which-events-to-log)
names the events that matter: logins that work and fail, refused access, and the use of sensitive data. Its list of
[data to exclude](https://cheatsheetseries.owasp.org/cheatsheets/Logging_Cheat_Sheet.html#data-to-exclude) names
passwords, session IDs, access tokens and sensitive personal data such as health data.

There was a second question. CareBridge searches the FHIR server for names and record numbers, and [ADR
13](0013-show-patient-data-only-on-request.md) said that the HAPI server writes them to its log. That was assumed. It
had to be tested.

## Decision

**One table, `audit_entry`, in CareBridge's own database (migration `V15`).** An entry has a time, an event, who did
it, and what it concerns:

| Column | Holds |
|---|---|
| `occurred_at` | The database's clock at the insert |
| `event` | What happened, from `AuditEvent` in the code |
| `actor_type`, `actor_name` | `USER` and a user name, `SENDER` and the name of a token, `COMMAND_LINE` and the operating-system user who ran a command of the jar, or `UNKNOWN` without a name |
| `message_id`, `patient_id` | CareBridge's message ID, or the FHIR server's ID of a patient. Never a record number |
| `subject` | The user or token that a command created or changed |
| `detail` | A few words from a fixed set that CareBridge writes, such as `family name` or `role OPERATOR` |
| `found`, `found_more` | How many patients a search or lookup found, and whether there were more than it showed |

**What is recorded:**

| Event | Who | When |
|---|---|---|
| `LOGIN`, `LOGIN_FAILED`, `LOGOUT` | The user | A login that works or fails, and a logout |
| `ORIGINAL_MESSAGE_VIEWED` | The user | The original text of a message was sent to them |
| `MESSAGE_PATIENTS_FOUND` | The user | They looked up the patient of a message: the message and how many were found, not who |
| `PATIENTS_SEARCHED` | The user | A patient search: the field and how many were found, never the value |
| `PATIENT_VIEWED`, `LAB_REPORTS_VIEWED` | The user | A patient's page or lab results, by the FHIR server's ID. A patient who does not exist is not recorded |
| `RETRY_REQUESTED` | The user | **Try again now**, before the attempt |
| `BIRTH_DATE_APPROVED` | The user | A supervisor approved an update with another birth date: the message and the FHIR server's ID of the patient, never a date. In one transaction with the claim of the attempt ([ADR 23](0023-let-a-supervisor-approve-another-birth-date.md)) |
| `MESSAGE_REFUSED` | The sender, or unknown | HTTP intake refused: no token, an unknown or revoked token, or another source |
| `AUDIT_TRAIL_READ` | The user | A page of the audit trail was read |
| `USER_*`, `SENDER_TOKEN_*` | The operating-system user, `COMMAND_LINE` | `scripts/users.sh` and `scripts/senders.sh` created, changed, disabled, enabled or revoked something |

**Never a patient's name, record number or birth date, a search term, a password or a token.** The types make this
hard to get wrong: an entry is built from an enum, an ID, a number, or a name that CareBridge has already checked. Text
that a person typed never reaches it. For a failed login, the user name is recorded only if such a user exists,
otherwise the actor is `UNKNOWN`. People sometimes type their password into the user name field, and that must not end
up in the trail. The cheat sheet does not mention this case; it is our own reasoning. A user name that exists is not a
secret from the supervisors who read the trail.

**The database refuses to change or remove an entry.** A trigger raises an error for `UPDATE` and `DELETE` on any row,
and a second one for `TRUNCATE`, which [can only be caught by a statement-level
trigger](https://www.postgresql.org/docs/16/sql-createtrigger.html). The tests show that all three fail and the rows
stay. CareBridge has no endpoint that changes an entry either: every address but `GET /api/audit` is refused.

**Supervisors read it, on a page and through `GET /api/audit`.** Operators get `403`. The page lists the newest first,
in pages with a cursor like the message list ([ADR 14](0014-page-messages-with-a-cursor.md)), and filters by event, by
who and by time. An entry links to its message or patient, whose page records whoever opens it. Reading the trail is
itself recorded, before the answer is sent. The page asks only when the supervisor does, never by polling, and keeps
nothing in the browser's cache, because who looked at which patient is close to patient data.

**Who acts comes from security, in the same way as the sender.** A controller takes an `Actor` parameter. A resolver in
the security package fills it from the login or the sender token, like `SenderArguments` does for the sender. The
`audit` package knows nothing of the other packages, and an architecture test says so. The existing rules did not have
to change.

**Who sent an accepted message is a column of the message, `sent_by` (`V16`), not an entry.** It is written in the same
insert as the message, so it can never be missing or point to a message that was not stored, and machines that send
thousands of messages do not bury what people did. A refused message has no row of its own, so a refusal is an entry.
MLLP has no token, so `sent_by` is empty there.

**If the entry cannot be written:**

| Action | Then | Why |
|---|---|---|
| Patient data, the original message, the patient of a message, the audit trail, a retry, an approval | Nothing is shown or done. `500` that says so | Data that was seen without a record is what the trail is for |
| Login, failed login, logout | It goes ahead, and the error is logged | Otherwise a full or broken audit table locks everybody out, also the supervisor who must look at it |
| Refused intake | The message is refused anyway, and the error is logged | A refusal changes nothing. Failing it would not help |
| Commands of the jar | The change and the entry are in one transaction. Without the entry, nothing changes | Nobody waits on a command |

**The FHIR server's log: tested, and fixed.** With the real HAPI image (`hapiproject/hapi:v9.0.0-1`), its logger
`fhirtest.access` writes the parameters of each search, which HAPI's
[`LoggingInterceptor`](https://hapifhir.io/hapi-fhir/apidocs/hapi-fhir-server/ca/uhn/fhir/rest/server/interceptor/LoggingInterceptor.html)
calls `${requestParameters}`. A search with `GET` logged `Params[?_count=51&family=…]` with the name, and a search by
record number logged the number. A `POST` to `_search` with a form logged them too, so that is not a way out. A
[batch](https://hl7.org/fhir/R4/http.html#transaction) whose entry is the search logged `Params[]`. CareBridge now
sends every search for a name or a record number in the body of a batch: the patient search, the patient of a message,
and the writers' lookup of a patient or a visit by its number. `FhirServerLogIntegrationTest` checks this with the real
container. It also checks that an ordinary search does log the name, so that the test would notice if the log changed.

## Consequences

- **Whoever controls the database can still change the trail.** The owner of the table can disable the triggers with
  [`ALTER TABLE`](https://www.postgresql.org/docs/16/sql-altertable.html#SQL-ALTERTABLE-DESC-DISABLE-ENABLE-TRIGGER) or
  drop the table. A superuser can also set
  [`session_replication_role`](https://www.postgresql.org/docs/16/runtime-config-client.html#GUC-SESSION-REPLICATION-ROLE)
  to `replica`, which skips triggers. CareBridge connects as the owner today. The triggers stop mistakes and casual
  edits, not somebody who has the database. Two later steps would help: CareBridge connecting as a role that may only
  insert and read, and a hash chain, in which each entry carries a hash of the one before it, so that a removed or
  changed entry can be noticed. Neither is built.
- There is no retention. Entries are kept for ever, and nothing removes old ones. How long a hospital must keep them
  is a decision for the hospital and the law that applies to it.
- A search entry says how many patients were found, not which ones. A supervisor who opened one of them is recorded
  when they did.
- A session that ends because nobody used it for 15 minutes is not recorded as a logout. Only a logout is.
- Retries that CareBridge starts by itself are not entries. The attempts of each message record them.
- Nothing limits refused requests. Somebody without a token can fill the table, as they can fill the log today
  ([ADR 21](0021-give-each-sender-a-token.md)).
- A login can happen without an entry, if the database fails exactly between the two. The error log says so.
- Order numbers of lab results are still in the FHIR server's log. The lab-results writer looks up reports and results
  by order number with `POST _search`, which is not a name or a record number and stayed as it was.
- **The FHIR server also stores the searches in its database.** HAPI keeps each search, with its parameters, in its
  table `hfj_search` so that it can [reuse the results](https://hapifhir.io/hapi-fhir/docs/server_jpa/configuration.html#search-result-caching).
  That is true for a batch as well. CareBridge already asks it not to reuse results, with `Cache-Control: no-cache`, and
  the rows are still written. In a test, `Cache-Control: no-store` left no row, but HAPI's documentation does not
  promise that, so CareBridge does not rely on it. The FHIR server's database holds the patients themselves anyway.
