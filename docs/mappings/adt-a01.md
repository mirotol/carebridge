# ADT^A01, A08, A03, A13 and A11 (admission, update, discharge, and their cancellation) to FHIR R4

What CareBridge reads from the HL7 v2.5.1 messages of an admission system, and what it writes to a FHIR `Patient` and
`Encounter`. The mapping follows HL7's [v2-to-FHIR guide](https://hl7.org/fhir/uv/v2mappings/); differences are listed
[below](#differences-from-the-official-guide). [Merges](adt-a40.md) and [lab results](oru-r01.md) have documents of
their own.

| Message | When it is sent | Structure (MSH-9.3) | What is different here |
|---|---|---|---|
| `ADT^A01` Admission | A visit begins | `ADT_A01` | |
| `ADT^A08` Update | Something has changed, and no other event fits | `ADT_A01` | [Can be about the patient only](#an-update-without-a-visit) |
| `ADT^A03` Discharge | A visit has ended | `ADT_A03` | [Always ends the visit](#the-end-of-a-visit) |
| `ADT^A13` Cancelled discharge | A visit has not ended after all | `ADT_A01` | [Always removes the end](#the-end-of-a-visit) |
| `ADT^A11` Cancelled admission | A visit does not take place after all | `ADT_A09` | [Always cancels the visit](#a-cancelled-visit) |

Each of them says how things are now, not what has changed. So they have the same fields and the same checks, and each
of them creates the patient and the visit if they are not known yet.
[HL7 v2.5.1, chapter 3](https://www.hl7.eu/HL7v2x/v251/std251/ch03.html) describes the events and the segments.

## Fields

| HL7 v2 | Meaning | FHIR | If missing | If not usable |
|---|---|---|---|---|
| EVN-2 | Recorded time | Not written. It shows [which message is newer](#when-only-a-part-of-a-message-is-used) | Warning | Warning |
| EVN-6 | When the event occurred | In a discharge without PV1-45: [`Encounter.period.end`](#the-end-of-a-visit). Otherwise ignored | Kept | Rejected |
| PID-3 | Medical record number (type `MR`) | `Patient.identifier` | Rejected | Rejected |
| PID-5 | Name | `Patient.name` | Kept, or [marked as unknown](#missing-values) | |
| PID-7 | Birth date | `Patient.birthDate` | Kept | Rejected |
| PID-8 | Administrative sex | `Patient.gender` | Kept, or [`unknown`](#missing-values) | Warning, as if missing |
| PID-10 | Race | [Extension `us-core-race`](#race-and-ethnicity). Never shown | Kept | Warning. The text is used, or else as if missing |
| PID-11 | Address | [`Patient.address`](#address) | Kept | Warning, as if missing |
| PID-13 | Home phone, also mobile and email | [`Patient.telecom`](#phone-and-email) | Kept | Warning, as if missing |
| PID-14 | Business phone | [`Patient.telecom`](#phone-and-email) | Kept | Warning, as if missing |
| PID-22 | Ethnic group | [Extension `us-core-ethnicity`](#race-and-ethnicity). Never shown | Kept | Warning. The text is used, or else as if missing |
| PV1-2 | Patient class | `Encounter.class`, and `Encounter.status` unless the visit has ended or is cancelled | Rejected | Rejected |
| PV1-4 | Admission type | `Encounter.type` | Kept, or [marked as unknown](#missing-values) | Warning, as if missing |
| PV1-19 | Visit number | `Encounter.identifier` | Rejected. In an update: [no visit](#an-update-without-a-visit) | Rejected |
| PV1-44 | Admission time | `Encounter.period.start` | Kept | Rejected |
| PV1-45 | Discharge time | `Encounter.period.end`, and [`Encounter.status`](#the-end-of-a-visit) | Kept. In a discharge: warning. In a cancelled discharge or admission: removed | Rejected. In a cancelled discharge or admission: warning |

"Kept" means that an existing value stays as it was, and that a new resource is created without one.
`Encounter.subject` refers to the patient found or created from PID-3.

The header decides whether a message is read at all: the sender (MSH-3 and MSH-4) must be configured, MSH-9 must be one
of the five in the table above or belong to one of the other two documents, MSH-10 must hold a control ID, MSH-11 must
be the configured processing ID (`P` for production unless it is changed), MSH-12 must be `2.5.1`, and MSH-18 must name
a supported character set or be empty. MSH-15 and MSH-16 must not ask for enhanced acknowledgment. [ADR
17](../adr/0017-receive-messages-over-mllp.md) explains the rules for MSH-11, MSH-15 and MSH-16.

Every other field is ignored without a warning. The original message is stored unchanged, so nothing is lost.

## Empty fields

| In the message | Meaning | Effect |
|---|---|---|
| `\|\|` | Nothing was said | The existing value stays |
| `\|""\|` | The value was removed | The existing value is cleared |
| `\|value\|` | A value was given | The existing value is replaced |

A field that a message must have (PID-3, PV1-2 and PV1-19) cannot be removed this way, so `""` counts as missing there.

## Missing values

Three values may be missing in a message, but not in a resource that follows [US
Core](https://hl7.org/fhir/us/core/STU6.1/general-requirements.html#missing-data). If neither the message nor the FHIR
server has one, or if `""` removes it, CareBridge says that it is unknown:

| Missing | FHIR | Warning |
|---|---|---|
| Name | `"name": [{ "extension": [{ "url": "http://hl7.org/fhir/StructureDefinition/data-absent-reason", "valueCode": "unknown" }] }]`, unless the patient has another name, such as a maiden name | `MISSING_VALUE` at PID-5 |
| Gender | `"gender": "unknown"` | `MISSING_VALUE` at PID-8, unless the message has a code that is not in the table. That has a warning already |
| Admission type | The code `unknown` from [data-absent-reason](http://terminology.hl7.org/CodeSystem/data-absent-reason) | None, because the field is often empty |

A real value always replaces these, and they never replace a real value. A message that changes nothing else does not
add them, and the warning comes only when a value becomes unknown. [ADR
28](../adr/0028-say-that-a-value-is-missing.md) has the reasons.

## The end of a visit

A visit has ended if its discharge time (PV1-45) is known, or if a discharge (A03) has said so. Its status is then
`finished`. Otherwise, or if a cancelled discharge (A13) has taken the end back, the status follows from the [patient
class](#codes). A visit whose admission was cancelled has [rules of its own](#a-cancelled-visit).

| PV1-45 | Effect |
|---|---|
| A time | The visit ends at this time, whatever the event is, except in an A13 |
| Empty | What is known stays. A visit that has ended stays `finished`, also after a new admission |
| `""` | The end is removed, and the visit is open again |
| Empty in an A03 | The time in EVN-6 is used. Without one, the visit is `finished` without an end time, unless one was known. Warning |
| `""` in an A03 | The visit is `finished` without an end time. EVN-6 is not used. Warning |
| Empty or `""` in an A13 | The end is removed, and the visit is open again |
| A time in an A13 | The same. The time is not used, and not checked. Warning |
| More than one time | Rejected. HL7 v2.5.1 allows [PV1-45](https://www.hl7.eu/HL7v2x/v251/std251/ch03.html#Heading166) to repeat, unlike PV1-44, but does not say what that means. The same time twice counts once |

The admission time and the discharge time are looked at together. One of them may come from an earlier message:

| Admission | Discharge | Result |
|---|---|---|
| `202612190815` | `202612190800` or `20261218` | Rejected at PV1-45. It is PV1-44 if the message has only an admission time |
| `202612190815` | `202612190815` | The visit starts and ends at this time |
| `202612190815` | `20261219` | `finished` without an end time, and a warning: FHIR cannot compare a time with a day on the same day |
| `202612190815` | `20261221` | The visit ends on `2026-12-21` |
| `20261219` in a later message | `202612191640`, known | Both known times stay: `20261219` agrees with `08:15` and says less |
| `20261219` in a later message | `202612191640`, known, no known start | The end stays. The start is left out, with a warning at PV1-44 |

A less precise time that agrees with the known one never replaces it, for the start and the end alike.

[ADR 19](../adr/0019-reopen-a-visit-only-when-told.md) has the reasons, and [ADR
25](../adr/0025-take-back-a-discharge-or-an-admission.md) those for the A13.

## A cancelled visit

A cancelled admission (A11) gives the visit the status `cancelled` and removes its end. The start stays, and is changed
if PV1-44 has a time. A time in PV1-45 is not used and not checked, and gives a warning.

| A newer message for a cancelled visit | Effect |
|---|---|
| Admission (A01) | The visit takes place after all. Its status and end follow [the rules above](#the-end-of-a-visit) |
| Update (A08), cancelled discharge (A13) | The other data are used, but the visit stays `cancelled` and has no end. A discharge time gives a warning at PV1-45 |
| Discharge (A03) | Rejected at PV1. A visit that did not take place cannot end |

A cancelled admission is rejected too if a newer discharge has ended the visit already. If it is newer than the
discharge, it cancels the visit. [ADR 25](../adr/0025-take-back-a-discharge-or-an-admission.md) has the reasons.

## An update without a visit

HL7 v2.5.1 requires the segment PV1 and the patient class (PV1-2) in an update, but not a visit number. If there is no
visit number, CareBridge changes only the patient. It does not check the rest of PV1 then, except that two different
discharge times are still rejected, and it accepts an update without that segment. If PV1 has an admission type, an
admission time or a discharge time, there is a warning at PV1-19, because CareBridge cannot know which visit they belong
to.

An admission, a discharge, or the cancellation of one of them without a visit number is rejected.

## Identifiers

An identifier is only unique together with whoever assigned it. The assigning authority in the message, such as
`HOSP_A`, is translated to a FHIR `system` URI that is configured for each source:

| HL7 v2 | FHIR |
|---|---|
| `12345^^^HOSP_A^MR` in PID-3 | `https://hospital-a.example/mrn` and `12345`, type `MR` |
| `V9001^^^HOSP_A^VN` in PV1-19 | `https://hospital-a.example/visit` and `V9001`, type `VN` |

Record numbers from authorities that are not configured are ignored. Two different record numbers from configured
authorities reject the message.

If a merge has retired the record number, the visit is used for the patient who stayed, but what the message says about
the patient is not. [The document about merges](adt-a40.md#later-messages-with-the-retired-number) has the rules.

## Name

- The name of type `L` (legal) is used, or else the first one without a type. It is written with the use `official`.
- The middle name becomes a second entry in `given`, because FHIR has no separate field for it.
- The new name replaces the whole official name, not only the parts that differ. Names with another use, such as
  `maiden`, stay.

## Address

PID-11 can have several addresses ([XAD](https://www.hl7.eu/HL7v2x/v251/std251/ch02a.html)). Each becomes one
`Patient.address`:

| HL7 v2 | FHIR |
|---|---|
| XAD-1.1 street address | First `line` |
| XAD-1.2 street name, XAD-1.3 number | One `line` each, unless the first line contains them |
| XAD-2 other designation | Last `line` |
| XAD-3, XAD-4, XAD-5, XAD-6 | `city`, `state`, `postalCode`, `country`, as sent |
| XAD-13 first and XAD-14 last date | `period`, as days. Dates that are not valid or contradict each other are left out, with a warning |

**XAD-7, address type** (table 0190)

| HL7 v2 | FHIR |
|---|---|
| `H` Home | `use: home` |
| `B` Firm, `O` Office | `use: work` |
| `C` Current or temporary | `use: temp` |
| `BA` Bad address | `use: old`, which FHIR explains as "no longer in use (or was never correct but retained for records)" |
| `M` Mailing | `type: postal` |
| `L` Legal, `P` Permanent, or nothing | Neither, because FHIR has no word for it |
| `N`, `BDL`, `BR` Birth, `F` Country of origin, `RH` Registry home | The address is ignored without a warning. It does not say where the patient is, and FHIR would take it for a current one |
| Anything else | The address is used without a type, with a warning |

An address needs a street, city, state, postal code or country. One of them is enough.

**The state is not checked or translated.** [US
Core](https://hl7.org/fhir/us/core/STU6.1/StructureDefinition-us-core-patient.html) wants the two-letter USPS code if
there is one, and allows any other text if not. `ON` for Ontario is fine. `New York` or `ny` should be `NY`, but is kept
as sent, without a warning, and the patient still claims the profile. [ADR
27](../adr/0027-claim-us-core-only-after-checking-it.md) says why.

## Phone and email

PID-13 and PID-14 can have several values too ([XTN](https://www.hl7.eu/HL7v2x/v251/std251/ch02a.html)). Each becomes
one `Patient.telecom`, or two if it has a number and an email address. [US
Core](https://hl7.org/fhir/us/core/STU6.1/StructureDefinition-us-core-patient.html) demands a `system` and a `value` in
every one, so a value without a complete number or an email address is left out, with a warning.

| In the message | `value` |
|---|---|
| XTN-5 to XTN-8, in pieces: `^^^^1^212^5550123^45` | `+1 212 5550123 X45`. Used first, because HL7 recommends this form. It needs XTN-7, the local number |
| XTN-12, a number that the sender could not take apart | As sent, with the extension from XTN-8 if it does not have it already |
| XTN-1, one text | The same. Used only if there is neither of the others |
| XTN-4, email address | As sent |

**XTN-3, equipment type** (table 0202), says what a number is:

| HL7 v2 | `system` |
|---|---|
| `PH` Telephone, or nothing | `phone`, because the fields are called "phone number". A beeper (`BPN`) in XTN-2 gives `pager` |
| `CP` Cellular phone | `phone`, with `use: mobile`, whatever XTN-2 says |
| `FX` Fax | `fax` |
| `BP` Beeper | `pager` |
| `MD` Modem, `TDD`, `TTY` | `other` |
| `Internet`, `X.400` | Only for an email address in XTN-4, which is always `email`. A number, or an email address in XTN-1, is not used, with a warning |

**XTN-2, use** (table 0201), says what it is for:

| HL7 v2 | `use` |
|---|---|
| `PRN` Primary residence | `home` |
| `WPN` Work | `work` |
| Nothing, `NET` Network address, `BPN` Beeper | `home` in PID-13, `work` in PID-14 |
| `ORN` Other residence, `VHN` Vacation home, `ASN` Answering service, `EMR` Emergency | None, because FHIR has no word for it |

A code outside its table counts as missing, with a warning.

## Several addresses and numbers

| In PID-11, PID-13 or PID-14 | Effect |
|---|---|
| Nothing, or only empty repetitions | What is known stays |
| `""` and no value | Everything that this field said before is removed |
| Values | They replace everything that this field said before |
| Values, but none that can be used | As if there was nothing, with a warning |

Each field changes only its own entries. An extension on each entry says which field it came from, so what PID-14 says
and what other systems have written stays when PID-13 changes. An entry that another system has already written in the
same way is not added again. [ADR 29](../adr/0029-remember-which-field-a-phone-number-came-from.md) has the reasons.

If they are missing, they are left out, without a [placeholder](#missing-values) and without a warning: US Core does not
demand them.

## Race and ethnicity

PID-10 and PID-22 become the US Core extensions
[`us-core-race`](https://hl7.org/fhir/us/core/STU6.1/StructureDefinition-us-core-race.html) and
[`us-core-ethnicity`](https://hl7.org/fhir/us/core/STU6.1/StructureDefinition-us-core-ethnicity.html) of the patient.

**CareBridge stores them on the FHIR server, but never shows them or uses them for a decision.** They are in no API
answer that is made from FHIR data, not in the UI, a log, a warning or the audit trail. The original message still
contains them, and a supervisor can open it, as before. [ADR
30](../adr/0030-store-race-and-ethnicity-without-showing-them.md) has the reasons.

| In PID-10 or PID-22 | Effect |
|---|---|
| Nothing, or only empty repetitions | What is known stays |
| `""` and no value | The extension is removed, whoever wrote it |
| Values | They replace the extension, whoever wrote it |
| Values, but none with a text or a code that can be used | As if there was nothing, with a warning |

**PID-10, race.** The codes are those of the CDC, with the system `urn:oid:2.16.840.1.113883.6.238`:

| HL7 v2 | `ombCategory` |
|---|---|
| `1002-5` | American Indian or Alaska Native |
| `2028-9` | Asian |
| `2054-5` | Black or African American |
| `2076-8` | Native Hawaiian or Other Pacific Islander |
| `2106-3` | White |
| `2131-1` | Other Race |

These are the codes of [table 0005](https://www.hl7.eu/HL7v2x/v251/std251/ch03.html), if the third component (CE-3) is
`HL70005` or empty. With `CDCREC`, the name of the CDC's list in [table
0396](https://terminology.hl7.org/CodeSystem-v2-0396.html), a more detailed code is allowed too, such as `2034-7`
Chinese. It becomes `detailed`. The category that it belongs to is not added, because nobody has said it.

**PID-22, ethnic group**

| HL7 v2 | `ombCategory` | Code system |
|---|---|---|
| `H` Hispanic or Latino | `2135-2` | `urn:oid:2.16.840.1.113883.6.238` |
| `N` Not Hispanic or Latino | `2186-5` | `urn:oid:2.16.840.1.113883.6.238` |
| `U` Unknown | `UNK` | [v3-NullFlavor](http://terminology.hl7.org/CodeSystem/v3-NullFlavor) |

These are the codes of [table 0189](https://www.hl7.eu/HL7v2x/v251/std251/ch03.html), if CE-3 is `HL70189` or empty.
With `CDCREC`, `2135-2`, `2186-5` and the details of the CDC's list are allowed, such as `2148-5` Mexican.

For both fields:

- **Two codes in one value.** HL7 lets a sender give a code of its own and one of the government for the same thing. It
  is enough if CareBridge knows one of them, wherever it is. If it knows both, both are used.
- **A code that it does not know**, or that is from another list, is left out with the warning `UNKNOWN_CODE`. The text
  stays.
- **The text** is what the message says in CE-2 or else CE-5, or else the name of the code. Several are joined with a
  comma.
- **Several races** become several codes in one extension. The same one twice counts once. US Core 6.1.0 allows five
  categories, so if a message has all six, "Other Race" becomes a `detailed` code.
- **Several ethnicities.** US Core allows one category. If the values contradict each other, such as `H` and `N`, only
  their texts are used, with the warning `INVALID_VALUE`. A detail contradicts `N` and `U` too, because all of them are
  kinds of "Hispanic or Latino".

If they are missing, they are left out, without a [placeholder](#missing-values) and without a warning.

## Codes

**PID-8, administrative sex** (table 0001)

| HL7 v2 | `Patient.gender` |
|---|---|
| `F` | `female` |
| `M` | `male` |
| `O` Other, `A` Ambiguous, `N` Not applicable | `other` |
| `U` | `unknown` |
| [Nothing, and no gender is known](#missing-values) | `unknown`, with a warning |

**PV1-2, patient class** (table 0004). The status is for a visit that [has not
ended](#the-end-of-a-visit) and [is not cancelled](#a-cancelled-visit).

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

A code outside its table is never guessed. It counts as missing, with a warning.

As a status or a class, `unknown` and `U` mean that the sender said "unknown". As a gender, `unknown` can also mean that
[nobody has sent one](#missing-values), or that CareBridge did not understand the code. The message that caused it then
has a warning at PID-8.

## Dates and times

| PV1-44 or PV1-45, sent by a source in New York | `Encounter.period.start` or `end` |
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
| The patient with this record number has another birth date. A supervisor can [approve it for an update](../adr/0023-let-a-supervisor-approve-another-birth-date.md) | PID-7 |
| More than one patient has this record number | PID-3 |
| The visit number belongs to another patient, or to more than one visit | PV1-19 |
| The visit would end before it starts | PV1-45 or PV1-44 |
| A discharge for a visit [that was cancelled](#a-cancelled-visit), or a cancelled admission for a visit that a newer discharge has ended | PV1 |

## When only a part of a message is used

A message has up to four parts: the patient (PID), the visit (PV1), the end of the visit (PV1-45), and whether the
visit takes place at all, which the event says. If a newer message has already written one of them, that part is left
out as a whole, also the fields that the newer message did not have. The others are still used. Each part that is left
out gives a warning with the code `SUPERSEDED`, at `PID`, `PV1`, `PV1-45` or `EVN`. The last one is only for a cancelled
admission that did not cancel the visit.

Only a message that says something about the end has the third part: every discharge, every cancelled discharge or
admission, and an admission or update whose PV1-45 has a time or `""`. So an update with an empty PV1-45 never overtakes
a discharge. Only an admission and a cancelled admission have the fourth part, so an update never overtakes them in it.
The order of arrival then does not change the result, with [few
exceptions](../adr/0025-take-back-a-discharge-or-an-admission.md#consequences). If only the third or the fourth part is
left, it is applied to the known visit, and the message fails with `UNKNOWN_VISIT` if the FHIR server no longer has it.

Newer is the message that was recorded later according to EVN-2, if both come from the same source. If the times
overlap, for example because both have the same minute, the one that arrived later is newer. The same holds if one of
the times cannot be used:

| EVN-2 | Warning at EVN-2 |
|---|---|
| Missing or `""`, or there is no EVN segment | `MISSING_VALUE` |
| Not a valid time, or skipped when the clocks went forward | `INVALID_VALUE` |
| More than five minutes later than the arrival of the message | `INVALID_VALUE` |

An update without a visit has only the first part. An admission that was recorded before it, and arrives after it, still
writes its visit.

The first three situations in the table above reject the message even if the part that they are about is outdated. If
only the visit is left, but the patient is no longer on the FHIR server, the message fails with `UNKNOWN_PATIENT`.
[ADR 18](../adr/0018-judge-age-by-the-recorded-time.md) has the reasons.

## Example

[`adt-a01-admission.hl7`](../../fixtures/hl7/adt-a01-admission.hl7), shown with one segment on each line:

```text
MSH|^~\&|ADT1|HOSP_A|CAREBRIDGE|CB|20261219083000||ADT^A01^ADT_A01|MSG00001|P|2.5.1
EVN||20261219083000
PID|1||12345^^^HOSP_A^MR||Example^Ada^M^^^^L||19700517|F||2028-9^Asian^HL70005~2106-3^White^HL70005|12 Example Street^Apt 4^Exampletown^NY^99999^USA^H||^PRN^PH^^1^212^5550100~^PRN^CP^^1^212^5550102~^NET^Internet^ada.example@example.com|^WPN^PH^^1^212^5550123^45||||||||N^Not Hispanic or Latino^HL70189
PV1|1|I|ICU^101^A||||||||||||||||V9001^^^HOSP_A^VN|||||||||||||||||||||||||202612190815
```

becomes:

```json
{
  "resourceType": "Patient",
  "meta": { "profile": ["http://hl7.org/fhir/us/core/StructureDefinition/us-core-patient"] },
  "extension": [
    {
      "extension": [
        {
          "url": "ombCategory",
          "valueCoding": { "system": "urn:oid:2.16.840.1.113883.6.238", "code": "2028-9", "display": "Asian" }
        },
        {
          "url": "ombCategory",
          "valueCoding": { "system": "urn:oid:2.16.840.1.113883.6.238", "code": "2106-3", "display": "White" }
        },
        { "url": "text", "valueString": "Asian, White" }
      ],
      "url": "http://hl7.org/fhir/us/core/StructureDefinition/us-core-race"
    },
    {
      "extension": [
        {
          "url": "ombCategory",
          "valueCoding": {
            "system": "urn:oid:2.16.840.1.113883.6.238",
            "code": "2186-5",
            "display": "Not Hispanic or Latino"
          }
        },
        { "url": "text", "valueString": "Not Hispanic or Latino" }
      ],
      "url": "http://hl7.org/fhir/us/core/StructureDefinition/us-core-ethnicity"
    }
  ],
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
  "telecom": [
    { "extension": [{ "url": "...", "valueString": "PID-13" }], "system": "phone", "value": "+1 212 5550100", "use": "home" },
    { "extension": [{ "url": "...", "valueString": "PID-13" }], "system": "phone", "value": "+1 212 5550102", "use": "mobile" },
    { "extension": [{ "url": "...", "valueString": "PID-13" }], "system": "email", "value": "ada.example@example.com", "use": "home" },
    { "extension": [{ "url": "...", "valueString": "PID-14" }], "system": "phone", "value": "+1 212 5550123 X45", "use": "work" }
  ],
  "gender": "female",
  "birthDate": "1970-05-17",
  "address": [
    {
      "extension": [{ "url": "...", "valueString": "PID-11" }],
      "use": "home",
      "line": ["12 Example Street", "Apt 4"],
      "city": "Exampletown",
      "state": "NY",
      "postalCode": "99999",
      "country": "USA"
    }
  ]
}
```

```json
{
  "resourceType": "Encounter",
  "meta": { "profile": ["http://hl7.org/fhir/us/core/StructureDefinition/us-core-encounter"] },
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
  "type": [
    {
      "coding": [
        {
          "system": "http://terminology.hl7.org/CodeSystem/data-absent-reason",
          "code": "unknown",
          "display": "Unknown"
        }
      ]
    }
  ],
  "subject": { "reference": "Patient/1000" },
  "period": { "start": "2026-12-19T08:15:00-05:00" }
}
```

The FHIR server assigns the resource IDs, so `Patient/1000` will differ. The `url` of each extension is
`https://carebridge.example/fhir/StructureDefinition/hl7-v2-field`.

`meta.profile` says that the patient follows the [US Core
6.1.0](https://hl7.org/fhir/us/core/STU6.1/StructureDefinition-us-core-patient.html) profile. CareBridge checks that
first. If a resource does not follow its profile, it is written without the claim and with the warning
`PROFILE_NOT_MET`. The profile for visits demands a type, which comes from PV1-4. This message has none, so the visit
says that its [type is unknown](#missing-values). [ADR 27](../adr/0027-claim-us-core-only-after-checking-it.md) has the
rules.

The same patient goes home in [`adt-a03-discharge.hl7`](../../fixtures/hl7/adt-a03-discharge.hl7). Only the end of the
visit is new:

```text
EVN||20261219165000
PV1|1|I|ICU^101^A||||||||||||||||V9001^^^HOSP_A^VN|||||||||||||||||||||||||202612190815|202612191640
```

```json
"status": "finished",
"period": { "start": "2026-12-19T08:15:00-05:00", "end": "2026-12-19T16:40:00-05:00" }
```

If that was a mistake, [`adt-a13-cancel-discharge.hl7`](../../fixtures/hl7/adt-a13-cancel-discharge.hl7) takes it back,
recorded at 17:30. The visit is `in-progress` again, and has no end. The next example does not need it.

On the next morning, [`adt-a08-new-name.hl7`](../../fixtures/hl7/adt-a08-new-name.hl7) brings a new surname. Its PV1-45
is empty, so the visit stays as it is, ended or not. It has no address and no phone number either, so those stay too.

In another story, the patient is not admitted after all. Instead of the discharge,
[`adt-a11-cancel-admission.hl7`](../../fixtures/hl7/adt-a11-cancel-admission.hl7) follows the admission, recorded at
09:45. The visit is then `cancelled`. Its start stays.

## Differences from the official guide

- **Discharge time (PV1-45):** the [guide](https://hl7.org/fhir/uv/v2mappings/ConceptMap-segment-pv1-to-encounter.html)
  looks at one message alone: with a discharge time the status is `finished`, and without one it
  follows from the patient class. CareBridge also looks at [what is known](#the-end-of-a-visit), so that an update does
  not reopen a visit.
- **Discharge (A03):** the guide has a map for the structure `ADT_A01`, but none for `ADT_A03`. CareBridge maps the
  segments EVN, PID and PV1 in the same way in both.
- **Cancelled discharge (A13):** the guide [maps the
  event](https://hl7.org/fhir/uv/v2mappings/ConceptMap-table-hl70003-to-encounter-status.html) to `in-progress`.
  CareBridge takes the status from the patient class, which differs only for `P` (`planned`) and `U` (`unknown`).
- **Cancelled admission (A11):** the status `cancelled` is the one in the guide. That only an admission changes it again
  is our own rule.
- **Event occurred (EVN-6):** the guide maps it to
  [`Provenance.occurredDateTime`](https://hl7.org/fhir/uv/v2mappings/ConceptMap-segment-evn-to-provenance.html).
  CareBridge uses it only as the end of a discharge without PV1-45, because HL7 v2.5.1 asks for PV1-45 only if the
  discharge did not happen at the time of the event.
- **Missing name, gender or admission type:** the guide does not say what to write. CareBridge follows [US
  Core](#missing-values).
- **Race and ethnicity:** the [guide](https://hl7.org/fhir/uv/v2mappings/ConceptMap-segment-pid-to-patient.html) says
  that a country should use an extension of its own, such as those of US Core, and has no map for the codes. The rules
  for [codes, texts and several values](#race-and-ethnicity) are our own.
- **Address ([XAD](https://hl7.org/fhir/uv/v2mappings/ConceptMap-datatype-xad-to-address.html)):** the guide writes the
  street name and the number as lines of their own, also if the first line has them. It keeps every type of address, and
  says nothing about those that are not where the patient is. It maps the county (XAD-9) by its text, but in v2.5.1 it
  is only a code, so CareBridge drops it, as it does the census tract (XAD-10) and the old county field (PID-12). The
  types `BI` and `SH` in the guide are from later versions of HL7 v2.
- **Phone and email ([XTN](https://hl7.org/fhir/uv/v2mappings/ConceptMap-datatype-xtn-to-contactpoint.html)):**
  - Without an equipment type, the guide writes a `system` that is only marked as unknown. US Core demands a real one,
    so CareBridge writes `phone`.
  - The guide maps both XTN-2 and the equipment type `CP` to `use`. CareBridge prefers `mobile`, and writes the system
    `phone`, which the guide leaves open.
  - The guide needs an area code to build a number from its pieces. CareBridge needs only the local number.
  - The guide uses XTN-4 only for the types `Internet` and `X.400`. In v2.5.1 it is always an email address, so
    CareBridge always uses it.
  - The guide sets the use `home` or `work` from the field only if XTN-2 is empty. CareBridge does so for `NET` and `BPN`
    as well, because they say what it is and not what it is for.
  - The guide also keeps the pieces in extensions. CareBridge drops them, and the comment in XTN-9. The use `PRS` and
    the type `SAT` in the guide are from later versions of HL7 v2.
- **Which field an entry came from:** the guide does not say how to change what an earlier message has written. The
  [extension](#several-addresses-and-numbers) is our own.
- **Time of birth:** the guide keeps it in an extension. CareBridge drops it.
- **Other identifiers and names:** the guide maps every repetition of PID-3 and PID-5. CareBridge uses one of each.
- **Recorded time (EVN-2):** the guide maps it to
  [`Provenance.recorded`](https://hl7.org/fhir/uv/v2mappings/ConceptMap-segment-evn-to-provenance.html). CareBridge
  uses it only to compare messages. It ignores the second component, the degree of precision, which HL7 keeps only for
  old systems.
- **Other fields:** the ward and bed (PV1-3) and doctors are not mapped, and neither is any segment other than EVN, PID
  and PV1.
