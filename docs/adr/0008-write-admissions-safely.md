# 8. Write admissions in one guarded transaction

Accepted, December 2026

## Context

Writing an admission means finding the patient, merging the changes, and saving the patient and the visit. Several
things can go wrong in between: the record number may belong to somebody else, another system may change the patient
after we read it, or the connection may fail when we cannot tell whether the write arrived.

## Decision

**Match on identifiers, and reject if in doubt.** The patient is found by medical record number and the visit by visit
number. The message is rejected if the birth date contradicts the known one, if several patients share the record
number, or if the visit belongs to another patient. CareBridge does not match on name and birth date, because two
people can share both.

**Write both resources in one transaction.** The server never holds a visit without its patient.

**Let the server refuse outdated writes.** Updates carry `If-Match` with the version that was read. New resources carry
`If-None-Exist` with the identifier and, for a patient, the birth date. After a conflict CareBridge starts again from
the new version, for at most five attempts.

**Validate before sending.** The server accepts some resources that break the rules of FHIR, such as an `Encounter`
without a class, so CareBridge checks them against base FHIR R4 itself.

**Answer after writing.** The sender learns the final outcome in the same request, instead of the `202 Accepted` that
[ADR 4](0004-store-messages-before-processing.md) describes. The message is still stored first.

## Consequences

- Lab results are written in the same way: all reports and results of a message in one transaction, or none. The patient
  and the visit are only looked up. [ADR 15](0015-change-a-final-result-only-with-a-correction.md) and
  [ADR 16](0016-do-not-create-a-patient-from-lab-results.md) have what is different.
- Writing the same admission again changes nothing, so CareBridge can retry after a timeout without first finding
  out what happened.
- If somebody creates a patient with the same record number but another birth date between our search and our write,
  two patients end up sharing that number. The next message for it is rejected for review. This was chosen over the
  alternative, in which the visit would have gone to the wrong person.
- Searches ask the server for fresh results. HAPI may otherwise repeat an earlier answer and miss a patient who was
  created moments ago.
- The sender waits for the FHIR server. If it is slow or down, the message is kept and
  [tried again later](0010-retry-from-the-database.md).
- A late admission message could reopen a visit that has ended. At first, [only the recorded
  time](0018-judge-age-by-the-recorded-time.md) prevented this. Now [a visit stays
  ended](0019-reopen-a-visit-only-when-told.md) unless a message removes the end, also if another system ended it
  directly on the FHIR server.
- Updates and discharges are written in the same way. An update without a visit writes only the patient.
