# 11. Keep messages for one patient in order

Accepted, December 2026

## Context

Retries can change the order of messages. If an admission fails, a later one with a new surname succeeds, and the first
one is then retried, the patient gets the old surname back.

Holding back everything from a source until the first message has gone through would be simpler. But then a single bad
message could stop a whole hospital.

## Decision

- **Only messages for the same patient wait.** The patient is the medical record number with its assigning authority.
- **The place in the queue is given when a message is read**, not when it arrives, because only then is the patient
  known. CareBridge decides about one patient at a time, so two messages cannot miss each other.
- **Waiting ends when the earlier message is finished**, also if it has failed. Otherwise one message could keep a
  patient's later admissions out of the record until somebody notices.
- **A person can restart a failed message, unless that could undo newer data.** It is refused if a newer message for
  the patient has been written or is being written.
- **A message that was overtaken before it was read is not used.** This happens if CareBridge stops right after saving
  it and the sender goes on to the next one. It becomes `FAILED` with the issue `SUPERSEDED`.

## Consequences

- During an outage, only the first message for each patient is tried. The others follow as soon as it is written.
- The order is certain only if the sender waits for each answer before it sends the next message.
- An overtaken or refused message may contain a visit that never reaches the FHIR server. Using the visit without the
  outdated name needs the event times that M6 will compare.
- Only `FAILED` messages can be restarted. Most rejected ones never got a place in the queue, so restarting them
  could undo newer data.
- The message table now holds the record number in a column of its own. It is patient data, so it stays out of the
  logs, and the message list and details leave it out. CareBridge uses it to
  [look up the patient of a message](0013-show-patient-data-only-on-request.md) on request.
