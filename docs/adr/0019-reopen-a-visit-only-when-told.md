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
| Empty | Not ended, or new | The status for the patient class, such as `in-progress`. In a discharge: `finished`, without an end |
| `""` | Any | No end, and the status for the patient class. In a discharge: `finished`, without an end |

So only `""` reopens a visit. This holds for a new admission with the same visit number too. HL7 has a message of its
own for a discharge that was a mistake, [ADT^A13](https://www.hl7.eu/HL7v2x/v251/std251/ch03.html#Heading17), which
CareBridge does not read yet.

**A discharge without a time still ends the visit, with a warning.** The event itself says that the patient has left.
The time when it was recorded is not used instead, because [that can be hours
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

**If FHIR cannot compare the two times, the end is left out, with a warning.** An admission at 08:15 and a discharge "on
19 December" can both be right. But FHIR requires that [the start is not after the
end](https://hl7.org/fhir/R4/datatypes.html#Period), and the validator refuses two times on the same day if only one of
them has a time of day. The visit is then `finished` without an end. The alternatives were worse: to fail a correct
message, or to invent a time.

**Each event is a type of its own** in the message list, so that a discharge is not called an admission.

## Consequences

- A late admission cannot reopen a visit, also if another system ended it directly on the FHIR server.
- A late discharge can be lost. If a newer update about the same visit does not mention the end, the visit stays open,
  because [an outdated part is left out as a whole](0018-judge-age-by-the-recorded-time.md). The discharge has a warning
  at PV1, and the visit ends with the next message that has the discharge time.
- If somebody is discharged by mistake and the hospital sends only an A13, the visit stays `finished`. CareBridge
  rejects the A13, and the sender gets an `AR`.
- A hospital that uses a visit number again for the next stay gets a wrong record: the old end stays, or the message is
  rejected because the new admission is after it.
- The validator compares in UTC, so "the same day" can also be the next day for an admission late in the evening.
- An update with another birth date is rejected, even if it corrects a mistake. Letting a person approve it needs to
  know who that person is, so it has to wait for the login.
