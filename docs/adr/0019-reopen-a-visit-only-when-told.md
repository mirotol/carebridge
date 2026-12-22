# 19. End a visit, and reopen it only when told

Accepted, December 2026

## Context

An admission system sends more than admissions. Two more messages matter for the same patient and visit:

- [ADT^A08](https://www.hl7.eu/HL7v2x/v251/std251/ch03.html#Heading12), update patient information: something about the
  patient or the visit has changed, such as a surname, and no other event fits.
- [ADT^A03](https://www.hl7.eu/HL7v2x/v251/std251/ch03.html#Heading7), discharge: the visit has ended.

Like an admission, each is a snapshot, so all three are read and written in the same way. But together they raise a
question that an admission alone does not. The [v2-to-FHIR
guide](https://hl7.org/fhir/uv/v2mappings/ConceptMap-segment-pv1-to-encounter.html) decides about one message at a time:
with a discharge time (PV1-45) the visit is `finished`, and without one the status follows from the patient class. An
update on the day after the discharge often has no PV1-45. By the guide alone, it would put the patient back in bed.

## Decision

**The status follows from what is known after the message, not from the message alone.** An empty PV1-45 [says
nothing](0006-change-only-what-the-message-states.md), so the known end stays, and with it the status:

| PV1-45 | The visit before | The visit afterwards |
|---|---|---|
| A time | Any | `finished`, with this end |
| Empty | Ended | Stays `finished`, and the end stays too |
| Empty | Not ended, or new | The status for the patient class, such as `in-progress`. In a discharge: `finished`, ending at the time in EVN-6 if there is one |
| `""` | Any | No end, and the status for the patient class. In a discharge: `finished`, without an end |

So among these three messages, only `""` reopens a visit. This holds for a new admission with the same visit number too.
HL7 has a message of its own for a discharge that was a mistake,
[ADT^A13](https://www.hl7.eu/HL7v2x/v251/std251/ch03.html#Heading17). Since [ADR
25](0025-take-back-a-discharge-or-an-admission.md), it has the same effect as `""`. That decision also covers a
cancelled admission: such a visit is `cancelled`, and the table above applies again only after a newer admission.

**The end of a visit is compared as a part of its own.** [ADR 18](0018-judge-age-by-the-recorded-time.md) leaves out a
part that a newer message has written. If the end belonged to the visit, an update recorded after the discharge, but
arriving before it, would overtake the discharge, although its empty PV1-45 says nothing about the end. The same two
messages would then give another result in another order. So a message writes the end only if it says something about
it: every discharge, every cancelled discharge or admission, and an admission or update whose PV1-45 has a time or `""`.

| A newer message has written | What is used |
|---|---|
| The visit, but not its end | Only the end and the status. The start is still checked against it |
| The end, but not the visit | The visit without the end. The status follows from the known end, as for an empty PV1-45 |

**A less precise time does not replace one that it agrees with.** An admission time of "19 December" says less than
08:15 on that day, but nothing else, so the known time stays, as for [birth
dates](../mappings/adt-a01.md#dates-and-times). Otherwise FHIR could no longer compare the start with a known end, and
the end would be lost.

**A discharge without PV1-45 takes the time from EVN-6.** HL7 v2.5.1 says that PV1-45 [is to be
used](https://www.hl7.eu/HL7v2x/v251/std251/ch03.html#Heading166) if the discharge did not happen at the time of the
event, and that EVN-6 has [the time when the event actually
occurred](https://www.hl7.eu/HL7v2x/v251/std251/ch03.html#Heading77). So a sender may leave PV1-45 empty. The v2-to-FHIR
guide maps EVN-6 only [to the Provenance](https://hl7.org/fhir/uv/v2mappings/ConceptMap-segment-evn-to-provenance.html),
so using it as the end is our own choice. It applies only to a discharge, and not if PV1-45 is `""`.

**A discharge without either still ends the visit, with a warning.** The event itself says that the patient has left.
The time when it was recorded, EVN-2, is not used instead, because [that can be hours
later](0018-judge-age-by-the-recorded-time.md).

**An unknown patient or visit is created, from each of the three messages.** The admission system decides who a patient
is, [unlike a laboratory](0016-do-not-create-a-patient-from-lab-results.md), and a snapshot is complete enough. A visit
that CareBridge first hears of in a discharge is created as `finished`.

**Only an update can be without a visit.** HL7 requires PV1 and the patient class in all three, but the visit number is
optional, and an update "can also be used for demographic information only". Such an update writes the patient and
nothing else. An admission or a discharge without a visit number is rejected, because it is about a visit and does not
say which one.

**A visit cannot end before it starts.** The message is rejected, whether the two times are both in it or one was known
before. Nobody can tell which of them is wrong.

**If FHIR cannot compare the two times, what the message brought is left out, with a warning.** An admission at 08:15
and a discharge "on 19 December" can both be right. But FHIR requires that [the start is not after the
end](https://hl7.org/fhir/R4/datatypes.html#Period), and the validator refuses two times on the same day if only one of
them has a time of day. If the message states the end, the visit is `finished` without an end. If it states only the
start, the start gives way, because the known end may be the only record of the discharge. The alternatives were worse:
to fail a correct message, or to invent a time.

**Each event is a type of its own** in the message list, so that a discharge is not called an admission.

## Consequences

- A late admission cannot reopen a visit, also if another system ended it directly on the FHIR server.
- A late discharge is not lost behind an update, but behind a newer message that mentions the end. If an update with
  `""` was recorded after the discharge, the visit stays open, and the discharge has a warning at PV1-45.
- A discharge that failed can be restarted after a newer update, because its end is still left to write.
- If somebody has removed the visit that a newer message wrote, a message with only the end left fails with
  `UNKNOWN_VISIT`, as one with only the visit left fails when the patient is gone.
- If somebody is discharged by mistake, the hospital has to say so, with an A13 or with `""` in PV1-45. Otherwise the
  visit stays `finished`.
- A hospital that uses a visit number again for the next stay gets a wrong record: the old end stays, or the message is
  rejected because the new admission is after it.
- The validator compares in UTC, so "the same day" can also be the next day for an admission late in the evening.
- An update with another birth date is rejected, even if it corrects a mistake. Since [ADR
  23](0023-let-a-supervisor-approve-another-birth-date.md), a supervisor can approve it.
