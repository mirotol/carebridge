# 23. Let a supervisor approve another birth date

Accepted, December 2026

## Context

CareBridge finds a patient by medical record number. If the birth date in a message contradicts the one that the FHIR
server has, the number may have led to somebody else, so the message is [rejected](0008-write-admissions-safely.md)
with an error at PID-7. That is right for a mix-up, and wrong for a correction: when the registration desk fixes a
mistyped birth date, the admission system sends an
[ADT^A08](https://www.hl7.eu/HL7v2x/v251/std251/ch03.html#Heading12), update patient information, and CareBridge
rejected it. [ADR 19](0019-reopen-a-visit-only-when-told.md) left this open until people could log in. Since [ADR
20](0020-log-in-with-a-session-and-two-roles.md) they can, and since [ADR 22](0022-keep-an-append-only-audit-trail.md)
what they do is recorded.

Only a person can tell the two cases apart, by comparing the message with the patient. Supervisors already see both.

## Decision

**A supervisor can approve a patient update that was rejected for its birth date alone.** `POST
/api/messages/{id}/birth-date-approval` needs the role `SUPERVISOR` and a CSRF token, like a retry. An operator gets
`403`. The message must be:

- `REJECTED`,
- an update (A08), and
- rejected with exactly one error, the one at PID-7 about another birth date. Warnings do not matter.

Otherwise the answer is `409` with the reason. The rule is checked before anything else, and again under the
patient's lock, because the message may change in between.

**The approval is a restart with one check left out, for one attempt.** The message gets a new attempt, as with a
retry ([ADR 10](0010-retry-from-the-database.md)), and that attempt skips the birth-date check. Every other check
still applies: one patient for the record number, the visit belongs to that patient, a visit does not end before it
starts. The attempt is made at once, and the answer is the message, whose status tells how it went. A newer A08
with yet another birth date is rejected again, and needs its own approval.

The approval holds for **that attempt only**. If the FHIR server is down, the attempt fails for a reason that may pass,
and CareBridge's next attempt by itself has no approval: it is rejected again, and the supervisor approves once more.
That is the stricter choice. An approval that waits in the queue for hours would apply to a record that may have changed
in the meantime, by a path that CareBridge does not see, such as another system that writes to the FHIR server.

**Event order follows the rules for a retry**
([ADR 11](0011-keep-messages-for-one-patient-in-order.md)), with one difference. A rejected update was read, so it has a
place in the patient's queue, unlike most rejected messages. It is refused:

- if a newer message has written the patient's data. Then the birth date in this one is outdated, and approving it
  would bring back old data. A retry would still write the visit in that case; an approval would have nothing to
  approve, so it is refused instead.
- while another message that writes the same thing for this patient is being written, or is going to be written first.

While the approved attempt runs, later messages for the patient wait for it, as they wait for any message.

**The FHIR server must still have exactly one patient with the record number.** CareBridge looks them up before the
approval, because the audit entry names the patient. With nobody or several, it refuses with `409`: then it is not
clear whose birth date would change, and the attempt would be rejected for another reason anyway.

**Recorded before anything is written, in one transaction with the claim.** The audit entry `BIRTH_DATE_APPROVED` has
the supervisor, CareBridge's message ID and the FHIR server's ID of the patient, never a birth date. It is added in the
same database transaction that claims the attempt. If the entry cannot be written, the claim is rolled back, nothing
reaches the FHIR server, and the answer is `500`. A refused approval leaves no entry, because nothing was claimed.
After the transaction, the attempt writes to the FHIR server. If that fails, the entry stays: an entry for an approval
that then failed is better than an approval without one, and the attempts of the message say what happened.

**The attempt keeps who approved it.** `processing_attempt.birth_date_approved_by` (migration `V17`) holds the
supervisor's user name for the approved attempt and null for every other one. The attempt's start is when it was
approved. The message detail shows it with the attempt, and `GET /api/messages/{id}/attempts` returns it as
`birthDateApprovedBy`. It belongs to the attempt, not the message, because the approval counts for that attempt alone.

**The UI offers it only where it can work.** On the message detail, supervisors see a section about the other birth
date while the message can be approved. A first button asks for confirmation and says what will happen; only the second
one sends the request. The supervisor compares the dates through the original message and the patient of the message,
which the page already has and the audit trail already records. There is no new view that shows both dates side by
side, which would be one more place that shows patient data.

## Left out

- **Admissions (A01) and lab results** with another birth date are still rejected without a way to approve them. An
  admission with a known record number and another birth date is more likely another person, and a lab result should
  not change a patient at all ([ADR 16](0016-do-not-create-a-patient-from-lab-results.md)). The sending system has to
  correct them.
- **One person approves.** A real hospital may want a second person to confirm a change of identity data. CareBridge
  has no second approver.
- **No reason is recorded.** The supervisor cannot add a note to the approval. Free text could hold patient data, and
  the audit trail holds only words that CareBridge chooses ([ADR 22](0022-keep-an-append-only-audit-trail.md)).
- **The old birth date is kept by the FHIR server, not by CareBridge.** The server keeps earlier versions of the
  patient ([`_history`](https://hl7.org/fhir/R4/http.html#history)); CareBridge does not show them.

## Consequences

- A supervisor who approves a mix-up puts another person's birth date into the record. The confirmation and the audit
  entry make that a deliberate act that can be traced, not an impossible one.
- During an outage, an approval may need to be repeated, because it holds for one attempt.
- An approval is refused once a newer message has written the patient, even if that message did not touch the birth
  date. The newer data wins, as everywhere else; the sender has to send the correction again.
- The audit entry is written with the claim, not with the outcome. Whether the update reached the FHIR server is in the
  message's attempts, not in the audit trail.
