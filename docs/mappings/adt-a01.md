# ADT^A01 (admission) to FHIR R4

What CareBridge reads from an HL7 v2.5.1 admission message, and what it writes to a FHIR `Patient` and `Encounter`.
The mapping follows HL7's [v2-to-FHIR guide](https://hl7.org/fhir/uv/v2mappings/); differences are listed
[below](#differences-from-the-official-guide).

## Fields

| HL7 v2 | Meaning | FHIR | If missing | If not usable |
|---|---|---|---|---|
| EVN-2 | Recorded time | Not written. It shows [which message is newer](#when-only-a-part-of-a-message-is-used) | Warning | Warning |
| PID-3 | Medical record number (type `MR`) | `Patient.identifier` | Rejected | Rejected |
| PID-5 | Name | `Patient.name` | Kept | |
| PID-7 | Birth date | `Patient.birthDate` | Kept | Rejected |
| PID-8 | Administrative sex | `Patient.gender` | Kept | Warning, kept |
| PV1-2 | Patient class | `Encounter.class` and `Encounter.status` | Rejected | Rejected |
| PV1-4 | Admission type | `Encounter.type` | Kept | Warning, kept |
| PV1-19 | Visit number | `Encounter.identifier` | Rejected | Rejected |
| PV1-44 | Admission time | `Encounter.period.start` | Kept | Rejected |

"Kept" means that an existing value stays as it was, and that a new resource is created without one.
`Encounter.subject` refers to the patient found or created from PID-3.

The header decides whether a message is read at all: the sender (MSH-3 and MSH-4) must be configured, MSH-9 must be
`ADT^A01`, MSH-10 must hold a control ID, MSH-11 must be the configured processing ID (`P` for production unless it is
changed), MSH-12 must be `2.5.1`, and MSH-18 must name a supported character set or be empty. MSH-15 and MSH-16 must not
ask for enhanced acknowledgment. [ADR 17](../adr/0017-receive-messages-over-mllp.md) explains the rules for MSH-11,
MSH-15 and MSH-16.

Every other field is ignored without a warning. The original message is stored unchanged, so nothing is lost.

## Empty fields

| In the message | Meaning | Effect |
|---|---|---|
| `\|\|` | Nothing was said | The existing value stays |
| `\|""\|` | The value was removed | The existing value is cleared |
| `\|value\|` | A value was given | The existing value is replaced |

A field that a message must have (PID-3, PV1-2 and PV1-19) cannot be removed this way, so `""` counts as missing there.

## Identifiers

An identifier is only unique together with whoever assigned it. The assigning authority in the message, such as
`HOSP_A`, is translated to a FHIR `system` URI that is configured for each source:

| HL7 v2 | FHIR |
|---|---|
| `12345^^^HOSP_A^MR` in PID-3 | `https://hospital-a.example/mrn` and `12345`, type `MR` |
| `V9001^^^HOSP_A^VN` in PV1-19 | `https://hospital-a.example/visit` and `V9001`, type `VN` |

Record numbers from authorities that are not configured are ignored. Two different record numbers from configured
authorities reject the message.

## Name

- The name of type `L` (legal) is used, or else the first one without a type. It is written with the use `official`.
- The middle name becomes a second entry in `given`, because FHIR has no separate field for it.
- The new name replaces the whole official name, not only the parts that differ. Names with another use, such as
  `maiden`, stay.

## Codes

**PID-8, administrative sex** (table 0001)

| HL7 v2 | `Patient.gender` |
|---|---|
| `F` | `female` |
| `M` | `male` |
| `O` Other, `A` Ambiguous, `N` Not applicable | `other` |
| `U` | `unknown` |

**PV1-2, patient class** (table 0004)

| HL7 v2 | `Encounter.class` | Code system | `Encounter.status` |
|---|---|---|---|
| `E` Emergency | `EMER` | [v3-ActCode](http://terminology.hl7.org/CodeSystem/v3-ActCode) | `in-progress` |
| `I` Inpatient | `IMP` | v3-ActCode | `in-progress` |
| `O` Outpatient | `AMB` | v3-ActCode | `in-progress` |
| `P` Preadmit | `PRENC` | v3-ActCode | `planned` |
| `R` Recurring patient | `R` | [v2-0004](http://terminology.hl7.org/CodeSystem/v2-0004) | `in-progress` |
| `B` Obstetrics | `B` | v2-0004 | `in-progress` |
| `C` Commercial account | `C` | v2-0004 | `in-progress` |
| `N` Not applicable | `N` | v2-0004 | `in-progress` |
| `U` Unknown | `U` | v2-0004 | `unknown` |

The last five have no equivalent in v3-ActCode, so they keep their v2 code and its code system.

**PV1-4, admission type** (table 0007): `A`, `C`, `E`, `L`, `N`, `R` and `U` keep their code, with the system
[v2-0007](http://terminology.hl7.org/CodeSystem/v2-0007).

A code outside its table is never guessed. `unknown` means that the sender said "unknown", not that CareBridge did
not understand.

## Dates and times

| PV1-44, sent by a source in New York | `Encounter.period.start` |
|---|---|
| `202612190815` | `2026-12-19T08:15:00-05:00` |
| `202612190815+0200` | `2026-12-19T08:15:00+02:00`, because an offset in the message comes first |
| `20261219` | `2026-12-19`, because the result is never more precise than the message |
| `2026121908` | `2026-12-19` and a warning, because FHIR does not allow an hour without minutes |
| `202611010130` | `2026-11-01T01:30:00-04:00` and a warning, because this time happened twice that night |
| `202603080230` | Rejected, because the clocks skipped this time |

EVN-2 is not converted but read as a range, from the first to the last moment that it can mean. So an hour without
minutes is usable there, and a time that happened twice stands for both. [ADR
18](../adr/0018-judge-age-by-the-recorded-time.md) explains why.

A birth date is a calendar day. Any time of day in PID-7 is dropped, and the date is never moved between time zones.
A less precise date, such as `1970`, does not replace `1970-05-17`.

## When a message is not used although every field is readable

| Situation | Reported at |
|---|---|
| The patient with this record number has another birth date | PID-7 |
| More than one patient has this record number | PID-3 |
| The visit number belongs to another patient, or to more than one visit | PV1-19 |

## When only a part of a message is used

A message has two parts: the patient (PID) and the visit (PV1). If a newer message has already written one of them,
that part is left out as a whole, also the fields that the newer message did not have. The other part is still used.
Each part that is left out gives a warning with the code `SUPERSEDED`, at `PID` or `PV1`.

Newer is the message that was recorded later according to EVN-2, if both come from the same source. If the times
overlap, for example because both have the same minute, the one that arrived later is newer. The same holds if one of
the times cannot be used:

| EVN-2 | Warning at EVN-2 |
|---|---|
| Missing or `""`, or there is no EVN segment | `MISSING_VALUE` |
| Not a valid time, or skipped when the clocks went forward | `INVALID_VALUE` |
| More than five minutes later than the arrival of the message | `INVALID_VALUE` |

The situations in the table above reject the message even if the part that they are about is outdated. If only the
visit is left, but the patient is no longer on the FHIR server, the message fails with `UNKNOWN_PATIENT`. [ADR
18](../adr/0018-judge-age-by-the-recorded-time.md) has the reasons.

## Example

[`adt-a01-admission.hl7`](../../fixtures/hl7/adt-a01-admission.hl7), shown with one segment on each line:

```text
MSH|^~\&|ADT1|HOSP_A|CAREBRIDGE|CB|20261219083000||ADT^A01^ADT_A01|MSG00001|P|2.5.1
EVN||20261219083000
PID|1||12345^^^HOSP_A^MR||Example^Ada^M^^^^L||19700517|F
PV1|1|I|ICU^101^A||||||||||||||||V9001^^^HOSP_A^VN|||||||||||||||||||||||||202612190815
```

becomes:

```json
{
  "resourceType": "Patient",
  "identifier": [
    {
      "type": {
        "coding": [{ "system": "http://terminology.hl7.org/CodeSystem/v2-0203", "code": "MR" }],
        "text": "Medical record number"
      },
      "system": "https://hospital-a.example/mrn",
      "value": "12345"
    }
  ],
  "name": [{ "use": "official", "family": "Example", "given": ["Ada", "M"] }],
  "gender": "female",
  "birthDate": "1970-05-17"
}
```

```json
{
  "resourceType": "Encounter",
  "identifier": [
    {
      "type": {
        "coding": [{ "system": "http://terminology.hl7.org/CodeSystem/v2-0203", "code": "VN" }],
        "text": "Visit number"
      },
      "system": "https://hospital-a.example/visit",
      "value": "V9001"
    }
  ],
  "status": "in-progress",
  "class": {
    "system": "http://terminology.hl7.org/CodeSystem/v3-ActCode",
    "code": "IMP",
    "display": "inpatient encounter"
  },
  "subject": { "reference": "Patient/1000" },
  "period": { "start": "2026-12-19T08:15:00-05:00" }
}
```

The FHIR server assigns the resource IDs, so `Patient/1000` will differ.

## Differences from the official guide

- **Discharge time (PV1-45):** the guide sets the status from the patient class only if this field is empty.
  CareBridge does not read it, so a visit that has already ended would be marked as in progress.
- **Time of birth:** the guide keeps it in an extension. CareBridge drops it.
- **Other identifiers and names:** the guide maps every repetition of PID-3 and PID-5. CareBridge uses one of each.
- **Recorded time (EVN-2):** the guide maps it to
  [`Provenance.recorded`](https://hl7.org/fhir/uv/v2mappings/ConceptMap-segment-evn-to-provenance.html). CareBridge
  uses it only to compare messages. It ignores the second component, the degree of precision, which HL7 keeps only for
  old systems.
- **Other fields:** the ward and bed (PV1-3), address, phone and doctors are not mapped, and
  neither is any segment other than EVN, PID and PV1.
