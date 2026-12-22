# 26. Merge patients with the FHIR server's own operation

Accepted, December 2026

## Context

Sometimes a hospital registers a person twice, for example under a maiden name. When it finds out, it sends an
[ADT^A40](https://www.hl7.eu/HL7v2x/v251/std251/ch03.html#Heading46), merge patient: the record number in PID-3
survives, and the one in MRG-1 is retired. All visits and results of the retired one belong to the survivor from then
on. [HL7 says](https://www.hl7.eu/HL7v2x/v251/std251/ch03.html#Heading46) that the retired number "would then
logically never be referenced in future transactions", but a laboratory often learns of a merge late.

A wrong merge mixes the records of two people, and nobody can simply undo it.

[FHIR R4 does not define merging](https://hl7.org/fhir/R4/patient.html#merge), only the links
[`replaced-by` and `replaces`](https://hl7.org/fhir/R4/valueset-link-type.html) between two patients.

## Decision

### Who moves the data

**The FHIR server does, with its operation `Patient/$hapi.fhir.merge`.** In one transaction it moves everything that
refers to the retired patient, sets the links, makes that patient inactive, copies its record number to the survivor
with the use `old`, and leaves a `Provenance`.

| | The server's operation | A transaction of our own |
|---|---|---|
| What is moved | Every kind of resource | Only the kinds that we list. An allergy left on a retired record is a danger to the patient |
| Who else could do it | Only HAPI FHIR | Any FHIR server |
| If somebody else changes a resource meanwhile | Refused as a whole | The same, with `If-Match` |
| If the server cannot move one resource | Nothing is moved | We would have to notice it |

The first row decides.

**It is not in HAPI's documentation**, only in its [changelog](https://github.com/hapifhir/hapi-fhir/blob/v9.0.0/hapi-fhir-docs/src/main/resources/ca/uhn/hapi/fhir/changelog/8_8_0/7438-generic-merge-operation.yaml)
and source ([validation](https://github.com/hapifhir/hapi-fhir/blob/v9.0.0/hapi-fhir-jpaserver-base/src/main/java/ca/uhn/fhir/jpa/provider/merge/MergeValidationService.java),
[merge](https://github.com/hapifhir/hapi-fhir/blob/v9.0.0/hapi-fhir-jpaserver-base/src/main/java/ca/uhn/fhir/jpa/provider/merge/ResourceMergeService.java),
[references](https://github.com/hapifhir/hapi-fhir/blob/v9.0.0/hapi-fhir-storage/src/main/java/ca/uhn/fhir/replacereferences/ReplaceReferencesPatchBundleSvc.java)).
It can change with an upgrade, so `PatientMergeIntegrationTest` checks everything that we rely on.

**The retired patient is named by ID, and the survivor by record number.** The server keeps a copy of the request in the
`Provenance`. If the survivor is in there as a reference, it can never be merged into somebody else: the server tries to
change that reference too, and answers `500`. The number is not a weaker choice. CareBridge has just seen that exactly
one patient has it, and the server refuses if there are several. The number does not reach the server's log.

### When CareBridge refuses

The server compares no birth dates, so CareBridge does everything of that kind itself, just before the merge:

| Situation | Result |
|---|---|
| The birth dates of the message and the two patients are not all the same | `REJECTED` |
| Several patients have one of the numbers | `REJECTED` |
| The surviving number is retired itself, or its patient is not active | `REJECTED` |
| The retired number was merged into another one | `REJECTED` |
| The two are merged already | `SUCCEEDED` |
| Nobody has the retired number | `SUCCEEDED` with a warning. The merge is remembered, or a late message would create the duplicate after all |
| Only the surviving number is unknown | `FAILED` with `UNKNOWN_PATIENT`, to be retried after the admission, [as for lab results](0016-do-not-create-a-patient-from-lab-results.md) |

**Nobody can approve a merge with another birth date.** There is a way out: an update (A08) corrects the date, [a
supervisor approves that](0023-let-a-supervisor-approve-another-birth-date.md), and the hospital sends the A40 again
with a new control ID.

**A number in MRG-1 needs the type `MR`, as in PID-3.** The [example in the
standard](https://www.hl7.eu/HL7v2x/v251/std251/ch03.html#Heading381) has no type in either field. But one authority can
give out record numbers and visit numbers, and then only the type tells them apart. We do not guess about something that
cannot be undone. The [mapping document](../mappings/adt-a40.md) has the other rules for the message.

### A lost answer

The next attempt looks for the `replaced-by` link first. If it leads to the right patient, the merge is done.
CareBridge only [checks the survivor's claim of US Core](0027-claim-us-core-only-after-checking-it.md#after-a-merge) and
records the merge. The birth dates are not compared again.

If the earlier merge is still running on the server, the next attempt does not see the link and sends the merge again.
The server lets only one of the two finish. It refuses the other with `409`, or with `422` if the first was done just
before. In both cases CareBridge looks again, and finds the link.

### Messages with the retired number

Since the merge, [both numbers share one queue](0011-keep-messages-for-one-patient-in-order.md). A message with the
retired number counts for the survivor:

- Its visit, orders and results are used, by the usual rules. If the survivor has newer data for the same visit, those
  stay.
- **What it says about the patient is never used**, also not after an approval. The name on a retired record must not
  replace the right one. A warning at PID-3 says so, without the number.
- Its birth date is still a check, against the survivor. If it differs, the message is rejected, and nobody can approve
  it, because there is nothing to approve.
- It never creates anybody. If the FHIR server does not have the survivor, the message is `FAILED` with
  `UNKNOWN_PATIENT`.

### What a person sees

[FHIR says](https://hl7.org/fhir/R4/codesystem-link-type.html) that a patient with a `replaced-by` link "must no longer
be used". But the search still finds that patient, by the retired number and by the name. Whoever opens the record sees
no visits and no results, and could believe that there are none. So the operator UI marks such a record in every list.
Its page says first that it was replaced, and links to the record to use instead. The API has the fields `replaced` and
`replacedBy`.

- **Only a `replaced-by` link counts.** With a link `replaces`, `refer` or `seealso` a record is still in use. A patient
  who is only not `active` may not have come for years, or [may have
  died](https://hl7.org/fhir/R4/patient-definitions.html#Patient.active).
- **Each record shows its own link, and CareBridge does not follow it.** After B into A and A into Z, there is nothing
  to follow: the server also changes the link of B, so that A and B both lead straight to Z. Other systems can write
  longer chains, circles, and links to nobody. The reader then sees each step, and every record that they open is in the
  [audit trail](0022-keep-an-append-only-audit-trail.md).
- **A number with the use `old` is shown as retired**, apart from the current ones.

### What the server cannot merge

In each of these cases the message is `FAILED` at once and nothing has moved. Trying again would not help, and both
patients would wait for a day.

- **More than 512 resources refer to the retired patient.** The parameter `resource-limit` allows up to 10,000, but the
  time grows with the square of the number. On a laptop 500 took 3 seconds, 1,000 took 11 and 2,000 took 45, and
  CareBridge waits for 10. So we keep the server's default. The server answers `412`, which
  [elsewhere](0010-retry-from-the-database.md) is a conflict that passes.
- **The survivor has a link to the retired patient**, such as `seealso`. The server would answer every attempt with
  `409`, so CareBridge does not send it.
- **A resource refers to the retired patient and to somebody else in the same nested place.** The server answers `400`.
  The most likely one is an `Appointment` with a patient and a doctor. A `Group` with several members is another.
- **A third merge in a row.** B can be merged into A, and A into Z. If Z is then merged into Y, the server finds two
  links on A and answers `400` for the same reason.

## Consequences

- CareBridge depends on HAPI FHIR for merges. With another FHIR server, it would need a transaction of its own.
- The four cases above need somebody who changes the record on the FHIR server, and then presses retry. Asynchronous
  merging of large records would remove the first one.
- If a resource contains another one that refers to the retired patient, the server answers `500`. CareBridge cannot
  tell this from a failure that passes, so it tries for a day, and both patients wait. The same happens to a survivor
  whom another system has merged by ID. CareBridge writes no such resources itself.
- Between our check and the merge there is a moment in which another system could change a birth date. CareBridge's own
  messages cannot, because they wait.
- Another system can write to the retired patient while the merge runs, or later. That stays there. Only messages that
  come through CareBridge follow the merge.
- After an earlier merge has failed and a later one has succeeded, the numbers in the earlier one can be retired. A
  retry is then rejected, and the hospital has to send the merge again with the current numbers.
- A merge takes three requests, and one or two more to [check the claim of US
  Core](0027-claim-us-core-only-after-checking-it.md#after-a-merge). It can be eight if it has to look twice, so five
  tries stay well within [the lease](0010-retry-from-the-database.md).
- Nothing about the patient is taken over from the retired record except the identifiers. If the survivor's name or gender is
  [marked as unknown](0028-say-that-a-value-is-missing.md), it stays unknown until an update says it, although the
  retired record may have it.
- An undo is not offered. The server has an operation for it, but it answered `500` in our trial.
- "Find patient" shows the surviving patient, also for a message with the retired number.
