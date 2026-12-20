# 16. Do not create a patient from lab results

Accepted, December 2026

## Context

Lab results can arrive before the admission of their patient, because two systems send them. They name the patient with
a record number, a name and usually a birth date, so CareBridge could create a patient from that.

## Decision

**The message fails, and nobody is created.** It becomes `FAILED` with the issue `UNKNOWN_PATIENT`. Once the admission
has arrived, a person retries it.

- A laboratory does not decide who a patient is. It often has only a copy of the data, which can be wrong or old.
- An admission is rejected if [the birth date contradicts the known one](0008-write-admissions-safely.md). A patient who
  was created with a wrong birth date from the laboratory would block their own admission.
- A wrong record number would create a second patient without a visit, and the results would seem to have arrived.

**It is `FAILED` and not `REJECTED`**, because nothing is wrong with the message itself. A rejected message can never be
used. **It is not retried automatically**, because an unknown number can also be a wrong one, and no waiting helps then.

## Consequences

- Somebody has to look at the message and press a button. The results are missing in the record until then.
- The sender gets `500`, although CareBridge has the message. The answer says what to do.
- A hospital whose laboratory is often faster than its admissions would make this tedious. Trying again when an
  admission for the same record number has been written would be the next step.
- [A retry is refused only if a newer message has written the same thing](0011-keep-messages-for-one-patient-in-order.md),
  so the admission that came later does not stand in the way.
