# 5. Reject a message rather than guess

Accepted, December 2026

## Context

The HL7 library is lenient. It accepts an admission with no patient segment, and if a separator is missing it reads
the wrong field without complaint. In clinical data a wrong guess can put one person's information in another
person's record, which is harder to find and repair than a message that was refused.

## Decision

CareBridge processes a message only if all of this is certain:

- The sending application and facility are a configured source.
- The type is ADT^A01, ADT^A03, ADT^A08, ADT^A11, ADT^A13, ADT^A40 or ORU^R01 in HL7 version 2.5.1, and the bytes are
  valid in the character set that the message names.
- The processing ID is the one that this installation accepts, normally
  [`P` for production](0017-receive-messages-over-mllp.md).
- The sender does not ask for [another kind of acknowledgment](0017-receive-messages-over-mllp.md) than it will get.
- There is exactly one medical record number from an assigning authority configured for that source. Numbers from
  other authorities are ignored. [A merge](0026-merge-patients-with-the-servers-operation.md) has two, one in PID-3 and
  one in MRG-1, and they are different.
- An admission, a discharge, or the cancellation of one of them has a visit number with a configured authority, and a
  patient class. Only [an update can be without a visit](0019-reopen-a-visit-only-when-told.md).
- A discharge and a cancelled admission for the same visit [do not contradict each
  other](0025-take-back-a-discharge-or-an-admission.md).
- Lab results have an order number with a configured authority, and each result names its test and its status.
  [One that cannot be used](../mappings/oru-r01.md) rejects the whole message, because a report that silently lacks a
  result could mislead a doctor.

Otherwise the message is stored as `REJECTED`, with every problem listed rather than only the first. Each problem
names a field and never quotes its value.

A control ID counts once for each source. A repeat is stored as `DUPLICATE` and points to the first message. A
database constraint decides which message is first, so simultaneous deliveries cannot both win. A corrected message
needs a new control ID.

The library's own validation is off. It would refuse a message over a field we never read, and its error texts quote
patient data.

## Consequences

- Every new hospital needs its authorities configured before its messages are accepted.
- Some messages that a person could interpret are refused. The sender has to correct them.
- A repeat with different content was at first reported like any other repeat.
  [ADR 9](0009-answer-a-repeat-with-the-first-outcome.md) tells the two apart.
