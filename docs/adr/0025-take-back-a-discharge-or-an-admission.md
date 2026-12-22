# 25. Take back a discharge or an admission

Accepted, December 2026

## Context

A hospital sometimes has to take back what it has sent. HL7 v2.5.1 has an event for each case:

- [ADT^A13](https://www.hl7.eu/HL7v2x/v251/std251/ch03.html#Heading17), cancel discharge: a discharge was entered by
  mistake, or somebody decided that the patient stays after all.
- [ADT^A11](https://www.hl7.eu/HL7v2x/v251/std251/ch03.html#Heading15), cancel admission: an admission was entered by
  mistake, or somebody decided not to admit the patient after all.

Until now, CareBridge rejected both. A visit that was ended by mistake stayed `finished`, unless the hospital also
sent an update with `""` in [PV1-45, the discharge time](0019-reopen-a-visit-only-when-told.md). A visit that never
took place stayed `in-progress`.

## Decision

**Both are read like an admission.** Each is a snapshot too, so the data about the patient and the visit are used, an
unknown patient or visit is created, and a visit number is required. An A13 has the structure of an admission,
`ADT_A01`, and an A11 has `ADT_A09`.

**A time in PV1-45 does not count, and gives a warning.** The event itself says that the visit has no end. The sender
probably repeated the old time. It is not even checked whether that time is valid. Only two different times are still
rejected, [as in every message](../mappings/adt-a01.md#the-end-of-a-visit).

**Each is a type of its own**, `DISCHARGE_CANCELLED` and `ADMISSION_CANCELLED`, so that the message list does not call
it a discharge or an admission.

### A cancelled discharge

**The visit has no end afterwards, and its status follows from the patient class.** This is the same result as for `""`
in PV1-45. The [v2-to-FHIR guide](https://hl7.org/fhir/uv/v2mappings/ConceptMap-table-hl70003-to-encounter-status.html)
maps every A13 to `in-progress`. We differ from it for two classes: a preadmitted patient (`P`) is `planned`, and an
unknown class (`U`) is `unknown`. Otherwise the same visit would have another status after an A13 than after an update.

### A cancelled admission

**The visit is `cancelled`, and has no end.** The status is the one in the [v2-to-FHIR
guide](https://hl7.org/fhir/uv/v2mappings/ConceptMap-table-hl70003-to-encounter-status.html). FHIR also has
[`entered-in-error`](https://hl7.org/fhir/R4/valueset-encounter-status.html), but that would claim a mistake. An A11 can
also mean a change of plan, and it does not say which of the two it is.

**Only a newer admission with the same visit number brings the visit back.** It then gets the status that [ADR
19](0019-reopen-a-visit-only-when-told.md) describes. An update or an A13 changes the other data, but the visit stays
`cancelled`. What they say about its end is not used. A discharge time in an update gives a warning.

**A discharge that is newer than the cancellation is rejected.** A visit that did not take place cannot end. One of the
two messages is wrong, and nobody can tell which. For the same reason, an A11 is rejected if a newer discharge has ended
the visit already. An A11 that was recorded after the discharge is normal, and cancels the visit.

### The order of arrival

[ADR 18](0018-judge-age-by-the-recorded-time.md) compares the parts of a message one by one, and leaves out those that a
newer message has written. Until now there were three: the patient, the visit and its end. An A13 writes all three, and
needs nothing else. An A11 does:

- If it was compared with the visit, a newer update would have written that. An A11 that arrives late would not cancel
  anything, because of an update that only changed a name.
- If it was compared with the end, a newer admission with an empty PV1-45 would not have written that. A late A11 would
  cancel a visit that the hospital has opened again. And if every admission wrote the end, [a late discharge would be
  lost](0019-reopen-a-visit-only-when-told.md) behind it.

**So whether the visit takes place is a fourth part.** Every admission and every A11 writes it, and nothing else does.

**A discharge and an A11 also share a mark**, so that the one that arrives last knows whether the other is newer. The
end cannot tell them. A late A11 finds a visit that has ended, and a newer message has written the end. If that was a
discharge, the A11 contradicts it. If it was an update with a time in PV1-45, the visit is cancelled, as in the other
order. The mark is compared like a part, but nothing is stored for it on the FHIR server.

| Message | Patient | Visit | End | Takes place | Mark |
|---|---|---|---|---|---|
| A01 admission | Yes | Yes | If PV1-45 has a time or `""` | Yes | |
| A08 update | Yes | If it has a visit number | If PV1-45 has a time or `""` | | |
| A03 discharge | Yes | Yes | Yes | | Yes |
| A13 cancelled discharge | Yes | Yes | Yes | | |
| A11 cancelled admission | Yes | Yes | Yes | Yes | Yes |

This is the visit after two messages, in whichever order they arrive:

| Recorded first | Recorded later | The visit |
|---|---|---|
| Discharge | A13 | Open |
| A13 | Another discharge | `finished` |
| A13 | An update with an empty PV1-45 | Open |
| Admission, update, discharge or A13 | A11 | `cancelled` |
| A11 | Admission | The status that ADR 19 describes |
| A11 | Update or A13 | `cancelled` |
| A11 | Discharge | It depends: the one that arrives last is rejected |

A test applies every two and every three of these messages in every order. It leaves out only the cases in which the
order matters: an A11 with a newer discharge, and the one with an update under Consequences.

## Consequences

- CareBridge does not check whether there was a discharge or an admission. An A13 for a visit that is open changes only
  the other data, and an A11 for an unknown visit creates one that is `cancelled`.
- Nothing says which discharge or admission is cancelled. If a visit was ended, opened and ended again, only the
  recorded times tell whether an A13 is about the second end.
- If the EVN-2 of an A13 or A11 cannot be used, or is the same as that of the other message, the order of arrival
  decides. A discharge that arrives last then ends the visit after an A13, and is rejected after an A11.
- An A13 or A11 with another birth date is rejected, and [a supervisor cannot approve
  it](0023-let-a-supervisor-approve-another-birth-date.md). If the known date is the wrong one, the hospital sends an
  update, which can be approved, and then the A13 or A11 again with a new control ID.
- The earlier end is no longer on the visit. The FHIR server keeps it in the older version, and CareBridge keeps the
  discharge message.
- If a visit is cancelled, admitted again and discharged, and the discharge arrives before the second admission, it is
  rejected. The hospital has to send it again with a new control ID.
- With an update that has a discharge time instead of that discharge, the order of arrival matters too. A cancelled
  visit does not keep that time. If the second admission is the last of the three to arrive, the visit is open, although
  it may have ended. The update or the A11 then has a warning that the discharge has to be sent again. In every other
  order the visit is `finished`.
- A failed admission can be restarted after a newer update, because it can still say that the visit takes place.
- Messages from before this decision have neither the fourth part nor the mark. A late A11 can cancel a visit although
  one of them was a newer admission or discharge. As in ADR 18, that is accepted, because there is only test data.
- An A11 can also cancel the registration of an outpatient (A04), which CareBridge [does not read](../roadmap.md). HL7
  cancels a preadmission (A05) with another event, A38, which CareBridge does not read either.
