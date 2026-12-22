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
- **A person can restart a failed message, unless that could undo newer data.** It is refused if newer messages have
  written everything that it writes, or, for lab results, any of it. It is also refused while another message that
  writes the same thing, or a merge of the patient, is being written, or is going to be written first.
- **A message can be overtaken before it is read.** This happens if CareBridge stops right after saving it and the
  sender goes on to the next one. Lab results are then not used if the newer message writes the same thing. They
  become `FAILED` with the issue `SUPERSEDED`. An admission waits until the newer message is finished, and then writes
  [what is not outdated](0018-judge-age-by-the-recorded-time.md).
- **If the newer messages have failed, the overtaken one is used, and they get a place behind it.** They arrived
  later, so a person can still restart them, and they then wait for it. At first they kept their place. A restart was
  refused, or the older message was written last. Newer messages that are not finished keep their place, because the
  overtaken one may need what they write.
- **Which message is newer** was at first a question of arrival alone. For admissions from the same source, the
  [time when they were recorded](0018-judge-age-by-the-recorded-time.md) now comes first.
- **What "the same thing" is depends on the kind of message.** An admission writes the patient's data, like every
  other admission for the patient, and one visit. The two are compared separately. At first they counted as one thing,
  so a visit was lost with an outdated name. A message with lab results conflicts with one for the same patient that
  has at least one order number in common. At first, every newer message for the patient counted. But an admission
  cannot undo a lab result, and a result that failed because its patient was missing has to be restarted after the
  admission.
- **Waiting does not make this difference.** A lab result waits for an earlier admission, because it may need the
  patient that the admission creates.
- **The order can hold for two patients at once.** A merge says that two record numbers are the same person, and that
  one of them is retired. It waits for the earlier messages of both, and their later ones wait for it. Once it has
  succeeded, all messages of the retired number belong to the queue of the surviving one, also those that arrive later.
  Visits and orders are then compared across both numbers, but the patient's data only within one: what the hospital
  says about the retired record is not newer data about the surviving one. [ADR
  26](0026-merge-patients-with-the-servers-operation.md) says what a merge does.

## Consequences

- During an outage, only the first message for each patient is tried. The others follow as soon as it is written.
- The order of arrival is certain only if the sender waits for each answer before it sends the next message. Admissions
  that say when they were recorded do not depend on it.
- A visit in an overtaken message still reaches the FHIR server, without the outdated name. If the admission had failed,
  somebody has to restart it.
- If a failed message has several orders and a newer one has been used for one of them, the results of the others cannot
  be written by a restart either. The laboratory has to send them again.
- Only `FAILED` messages can be restarted. Most rejected ones never got a place in the queue, so restarting them
  could undo newer data.
- For a moment, recording a merge holds up the messages of every patient, and not only of these two. Merges are rare,
  and this way no message has to lock one more patient when it turns out that its number is retired.
- The key of the patient's data has the record number in it since the message table can merge patients. Messages from
  before that have a key without it, and newer ones are not compared with them. As in
  [ADR 18](0018-judge-age-by-the-recorded-time.md), that is accepted, because there is only test data.
- The message table now holds the record number in a column of its own, that of a second patient in another, and the
  numbers of visits and orders in a third. Another table holds the retired numbers. They are patient data, so they stay
  out of the logs, and the message list and details leave them out. CareBridge uses the record number to [look up the
  patient of a message](0013-show-patient-data-only-on-request.md) on request.
