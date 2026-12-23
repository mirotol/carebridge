# Roadmap

**M1 to M4 form the first usable version:** an admission message becomes a linked Patient and Encounter, survives
failures without creating duplicates, and can be inspected in a small UI.

| Milestone | Done when | Status |
|---|---|---|
| **M1 FHIR foundation** | One command starts and seeds the stack; a Java client searches patients | Done |
| **M2 Admissions** | An ADT^A01 message sent over HTTP is stored, mapped, validated and written in one transaction; bad input is rejected with a useful explanation | Done |
| **M3 Reliability** | Tests prove recovery from duplicates, outages and a timeout after a write | Done |
| **M4 Operator UI** | Message list and detail, retry button, patient view | Done |
| **M5 Lab results** | ORU^R01 messages become linked reports and observations, including corrections, and can be seen in the patient view | Done |
| **M6 MLLP and updates** | An interface engine sends messages over MLLP; A08 updates respect event order | Done |
| **M7 Secured demo** | Login, audit trail and a [guided demo](demo-walkthrough.md) | Done |
| **M8 Cancel and merge** | A hospital can take back a discharge (A13) or an admission (A11) and merge two records of one person (A40), and a late message cannot undo any of them | Done |
| **M9 US Core** | Every patient, visit, lab report and lab result that CareBridge writes from the example messages follows its [US Core 6.1.0 profile](adr/0027-claim-us-core-only-after-checking-it.md) and says so, a missing value is marked as missing, and a patient's address, phone, race and ethnicity are kept | Done |
| **M10 Monitoring** | One page shows which hospital systems have gone silent and whether messages are stuck, an outside tool can read the same numbers without seeing patient data, and a [walkthrough](silence-walkthrough.md) proves that a silent sender raises an alert | Done |

## Left out of M4

Ideas for the operator UI that the first version does not need. None of them has a milestone yet:

- An overview with numbers, such as how many messages failed today. It came with M10.
- A page for each connected system, with its settings. When it last sent something is on the overview since M10.
- A validator: paste a message and see what CareBridge would make of it, without storing it.
- The raw FHIR JSON of a patient or visit.
- Conditions in the patient view. The synthetic dataset already has them.

## Left out of M5

The [mapping document](mappings/oru-r01.md#what-is-ignored) says what happens to these today. None of them has a
milestone yet:

- Comments on results (NTE). They can change how a result should be read, so CareBridge warns about them.
- Documents and images, such as a report as a PDF.
- Microbiology: tests that belong to the result of another test, such as resistance after a culture.
- Specimens.
- The doctors who ordered the test or are responsible for the result.
- Earlier values of a corrected result in the operator UI. The FHIR server has them.

## Left out of M6

[ADR 17](adr/0017-receive-messages-over-mllp.md) and [ADR 19](adr/0019-reopen-a-visit-only-when-told.md) say what
happens to such messages today. None of these has a milestone yet:

- Other ADT events, such as A02 transfer and A04 registration. Cancelling a discharge (A13) or an admission (A11) and
  merging two patients (A40) were left out too, and came with M8.
- The enhanced acknowledgment mode (MSH-15 and MSH-16), in which a sender asks for one answer when a message is stored
  and another when it is used.
- Batches (`FHS`, `BHS`) and sequence numbers (MSH-13).
- MLLP over TLS. Until then, MLLP listens on the loopback address only.
- A hospital that uses a visit number again for the next stay. The old end of the visit stays, or the new admission is
  rejected.
- An engine that queues messages and tries again by itself. The [walkthrough](engine-walkthrough.md) sends without a
  queue, so that the sender gets CareBridge's own ACK.
- A container image of the engine from the project itself. It publishes none for 4.6 or later, so the walkthrough builds
  one from its release.

## Open design questions

- **M6, answered:** How is an update that arrives late recognized? By [the time when it was
  recorded](adr/0018-judge-age-by-the-recorded-time.md). Can the visit in an overtaken message still be used? Yes,
  without the patient's outdated data.
- **M7, answered:** An update that corrects a birth date is rejected, because it could be about somebody else. Who may
  approve it? A supervisor, since only supervisors see patient data. [ADR
  23](adr/0023-let-a-supervisor-approve-another-birth-date.md) says how: for one attempt of one update, recorded in the
  audit trail before anything is written.
- **M7, answered:** Wrong credentials count as a permanent failure. What should happen to messages when a login
  expires? Nothing changes yet: the FHIR server [still has no login](adr/0010-retry-from-the-database.md), only the
  people who use CareBridge do. It has to be decided if the FHIR server ever gets one.
- **M7, answered:** Who may see original messages? [Supervisors only](adr/0020-log-in-with-a-session-and-two-roles.md).
  Operators see a message's status, problems and attempts, but no patient data.
- **M7, answered:** Who may send messages over HTTP? Each sending system, with a token [for its own
  sources](adr/0021-give-each-sender-a-token.md). A login does not count. MLLP stays open on the loopback address until
  it has TLS.
- **M7, answered:** Who pressed retry? The [audit trail](adr/0022-keep-an-append-only-audit-trail.md) records it,
  with who looked at which patient, every login and the commands of the jar. Supervisors read it.
- **M7, answered:** The FHIR server logged the names and record numbers that CareBridge searches for. How can they be
  kept out of that log? CareBridge [sends those searches in the body](adr/0022-keep-an-append-only-audit-trail.md) of
  a batch, which the log leaves out. A test with the real server checks it.

## Left out of M7

[ADR 20](adr/0020-log-in-with-a-session-and-two-roles.md) to [ADR 23](adr/0023-let-a-supervisor-approve-another-birth-date.md)
and the README's [security limits](../README.md#security-limits) say what happens today. None of these has a milestone
yet:

- A limit on how often somebody may try a password or a token, and locking an account after failures.
- TLS for the UI, the API and MLLP. Until then, every service listens on the loopback address only, and the session
  cookie cannot be marked `Secure`.
- A second factor, such as a code from an app.
- A login for MLLP. It needs TLS with certificates for both sides, like MLLP over TLS in M6.
- Sender tokens that expire, or a reminder to rotate them.
- Sessions that survive a restart, and ending the open sessions of a user who is disabled.
- Approving an admission or lab results with another birth date, a second approver, and a note with the approval. An
  approval lasts for one attempt: if that attempt fails, the update is rejected again.
- Retention of the audit trail, a database role that may only add to it, and a hash chain that shows a changed entry
  ([ADR 22](adr/0022-keep-an-append-only-audit-trail.md)). A user who gets `403` is not an entry.
- Order numbers of lab results in the FHIR server's log, and the searches that the FHIR server stores in its own
  database (`hfj_search`).

## Left out of M8

[ADR 25](adr/0025-take-back-a-discharge-or-an-admission.md) and [ADR
26](adr/0026-merge-patients-with-the-servers-operation.md) say what happens today. None of these has a milestone yet:

- Undoing a merge. The FHIR server keeps the earlier versions, but somebody has to put them back by hand. The server's
  own operation for it failed in our trial.
- Merging a record that more than 512 resources refer to. The server can do that in the background, and CareBridge would
  have to wait for the result.
- [What the server cannot merge](adr/0026-merge-patients-with-the-servers-operation.md#what-the-server-cannot-merge) at
  all: an appointment with a patient and a doctor, a third merge in a row, two patients who are linked already, or a
  resource that refers to the retired patient and contains another one that does too.
- Finding [a reference that a merge leaves behind](adr/0026-merge-patients-with-the-servers-operation.md#consequences). If
  only a contained resource refers to the retired patient, the server reports success and does not move it. A search does
  not find it either, so somebody would have to read every resource that contains another one.
- Approving a merge of two patients with different birth dates. Today an update has to correct the date first.
- Transfer (A02) and registration (A04), and the other events that merge, move or renumber patients, accounts and visits
  (A41 to A51).
- Record numbers without the type `MR` in a merge. The examples in the standard have none, but CareBridge rejects them.

## Left out of M9

The resources follow the US Core 6.1.0 profiles. That is [not the same as a system that supports US
Core](adr/0027-claim-us-core-only-after-checking-it.md#consequences), which would need most of this list. None of it has
a milestone yet:

- Wards (PV1-3) and doctors (PV1-7, PV1-17, and those in lab results). They need `Location` and `Practitioner` resources,
  with rules of their own for finding the right one, as patients have. This is the biggest gap.
- Discharge disposition (PV1-36). An A13 has to take it back, so it needs the [ordering
  rules](adr/0025-take-back-a-discharge-or-an-admission.md) of the visit's end.
- Preferred language, tribal affiliation and specimens.
- The searches that US Core asks of a server, its `CapabilityStatement`, and SMART on FHIR.
- Tests for an official certification.

What a claim does not prove, and what CareBridge does not do about it:

- A LOINC code can be wrong, because [the check has no list of them](adr/0027-claim-us-core-only-after-checking-it.md#consequences).
- A better code can exist in a list that is only extensible, such as `NY` for `New York`. The check cannot judge that.
- A resource that another system changes on the FHIR server keeps its claim until CareBridge writes it again. Only a
  merge is [checked at once](adr/0027-claim-us-core-only-after-checking-it.md#after-a-merge).
- Resources from before M9 have no claim, and no placeholder for what is missing, until a message changes them.

Smaller gaps, with the reasons where the links lead:

- After a merge, a name or a gender that only the retired record has [is not taken
  over](adr/0028-say-that-a-value-is-missing.md#consequences), even if the survivor's is unknown.
- `unknown` as a gender does not say [whether somebody said so](adr/0028-say-that-a-value-is-missing.md#consequences).
- The extension that names the field of an address or a phone number [has no published
  definition](adr/0029-remember-which-field-a-phone-number-came-from.md#consequences).
- A less detailed race or ethnicity [replaces a more detailed
  one](adr/0030-store-race-and-ethnicity-without-showing-them.md#consequences), also from another system.

## Left out of M10

[ADR 31](adr/0031-give-each-sender-a-limit-for-silence.md) to
[ADR 33](adr/0033-ship-alert-rules-with-tests.md) say what this means today. None of it has a milestone yet:

- Delivering the alerts by email, phone or chat.
- Limits that depend on the time of day, and planned maintenance.
- Charts over time, for example in Grafana.
- Marking a failed message as seen. One that a newer message has replaced cannot be retried, so it stays failed.
- Following one message through several systems, and collecting logs in one place.
- Finding a single lost message by the sequence number (MSH-13). Silence shows only when all of them stop.

## Out of scope for now

Native FHIR intake, pharmacy messages, public hosting, a message broker, an external identity provider and cloud
deployment.
