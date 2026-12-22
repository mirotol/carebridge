# 25. Take back a discharge or an admission

Accepted, December 2026

## Context

A hospital sometimes has to take back what it has sent. HL7 v2.5.1 has an event for each case. This decision covers the
first of them:

- [ADT^A13](https://www.hl7.eu/HL7v2x/v251/std251/ch03.html#Heading17), cancel discharge: a discharge was entered by mistake, or somebody decided that the patient
  stays after all.

The other one, A11 for an admission, is [planned](../roadmap.md). CareBridge does not read it yet.

Until now, CareBridge rejected an A13. A visit that was ended by mistake stayed `finished`, unless the hospital also
sent an update with `""` in [PV1-45, the discharge time](0019-reopen-a-visit-only-when-told.md).

## Decision

**An A13 is read like an admission.** It has the same structure, `ADT_A01`, and it is a snapshot too. So the data about
the patient and the visit are used, an unknown patient or visit is created, and a visit number is required.

**The visit has no end afterwards, and its status follows from the patient class.** This is the same result as for `""`
in PV1-45. The [v2-to-FHIR guide](https://hl7.org/fhir/uv/v2mappings/ConceptMap-table-hl70003-to-encounter-status.html)
maps every A13 to `in-progress`. We differ from it for two classes: a preadmitted patient (`P`) is `planned`, and an
unknown class (`U`) is `unknown`. Otherwise the same visit would have another status after an A13 than after an update.

**A time in PV1-45 does not count, and gives a warning.** The event itself says that the discharge is cancelled. The
sender probably repeated the old time. It is not even checked whether that time is valid. Only two different times are
still rejected, [as in every message](../mappings/adt-a01.md#the-end-of-a-visit).

**An A13 always says something about the end.** So it writes all three parts of [ADR
19](0019-reopen-a-visit-only-when-told.md): the patient, the visit and its end. The [rules for late
messages](0018-judge-age-by-the-recorded-time.md) then need no addition:

| Recorded first | Recorded later | The visit, in whichever order the two arrive |
|---|---|---|
| Discharge | A13 | Open |
| A13 | Another discharge | `finished` |
| A13 | An update with an empty PV1-45 | Open |

**It is a type of its own**, `DISCHARGE_CANCELLED`, so that the message list does not call it a discharge.

## Consequences

- CareBridge does not check whether there was a discharge. An A13 for a visit that is open changes only the other data.
- Nothing says which discharge is cancelled. If a visit was ended, opened and ended again, only the recorded times tell
  whether an A13 is about the second end.
- If the EVN-2 of the A13 cannot be used, or is the same as that of the discharge, the order of arrival decides. A
  discharge that arrives last then ends the visit.
- An A13 with another birth date is rejected, and [a supervisor cannot approve
  it](0023-let-a-supervisor-approve-another-birth-date.md). If the known date is the wrong one, the hospital sends an
  update, which can be approved, and then the A13 again with a new control ID.
- The earlier end is no longer on the visit. The FHIR server keeps it in the older version, and CareBridge keeps the
  discharge message.
