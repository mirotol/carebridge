# ADT^A40 (merge patient) to FHIR R4

What CareBridge reads from the HL7 v2.5.1 message that merges two records of one person, and what happens on the FHIR
server. [HL7 v2.5.1, section 3.3.40](https://www.hl7.eu/HL7v2x/v251/std251/ch03.html#Heading46) describes the event, and
[section 3.6.2](https://www.hl7.eu/HL7v2x/v251/std251/ch03.html#Heading366) what merging means. [ADR
26](../adr/0026-merge-patients-with-the-servers-operation.md) has the reasons for the rules here.

The v2-to-FHIR guide has [no map for this message](https://hl7.org/fhir/uv/v2mappings/message_maps.html), and its [map
for the MRG segment](https://hl7.org/fhir/uv/v2mappings/ConceptMap-segment-mrg-to-account.html) covers only account
numbers. So everything here is our own choice.

## Fields

| HL7 v2 | Meaning | Use | If missing | If not usable |
|---|---|---|---|---|
| EVN-2 | Recorded time | Not written. It shows which of two merges of the same number is newer | Warning | Warning |
| PID-3 | The record number that stays (type `MR`) | Finds the surviving `Patient` | Rejected | Rejected |
| PID-7 | Birth date | Only checks that it is the same person | Not checked | Rejected |
| MRG-1 | The record number that is retired (type `MR`) | Finds the retired `Patient` | Rejected | Rejected |
| MRG-5 | Prior visit number | None | | Rejected if there is one, because it asks for a visit to be renumbered |

The structure (MSH-9.3) must be `ADT_A39`. The rest of the header has the [same rules as an
admission](adt-a01.md#fields).

**Both numbers are chosen in the same way.** Each needs the type `MR` and an authority that is configured for the
source. Numbers of other types or from other authorities are ignored, and two that would do are rejected. HL7 also
allows the numbers to be paired by their place in the list, if both sides have agreed on it. CareBridge does not look at
the place.

**A number without a type is rejected**, although the examples in the standard have none. The sender or an interface
engine has to add it.

**One merge in each message.** HL7 allows several, mostly to renumber accounts or visits. CareBridge rejects them.
It also rejects a message whose segments are not in the order that HL7 defines, because one of them could be a second
merge.

Everything else is ignored without a warning, also the name and the address in PID and a visit in PV1. HL7 recommends a
separate update (A08) for what else has changed. Account numbers (MRG-3) and alternate visit numbers (MRG-6) mean
nothing here, because CareBridge does not store any. The original message is stored unchanged.

## On the FHIR server

| Resource | After the merge |
|---|---|
| Everything that referred to the retired patient | Refers to the survivor. [One kind of reference stays behind](../adr/0026-merge-patients-with-the-servers-operation.md#consequences) |
| The surviving `Patient` | Has a link `replaces` to the other, and also the retired number, with the use `old`. All other data stay, also a [name or a gender that is marked as unknown](adt-a01.md#missing-values) |
| The retired `Patient` | Is not `active`, and has a link `replaced-by` to the survivor. All other data stay, such as the name, the address, and the race and ethnicity |
| A new `Provenance` | Lists what was changed |

Resources that followed their [US Core](https://hl7.org/fhir/us/core/STU6.1/) profile before the merge still do, and say
so. There is one exception: the server copies all identifiers of the retired patient, and another system may have
written one without a `system` or a `value`. The survivor then breaks the profile, so CareBridge [takes the claim
back](../adr/0027-claim-us-core-only-after-checking-it.md#after-a-merge), with the warning `PROFILE_NOT_MET` at PID.

Before the merge CareBridge checks the birth dates of the message and of both patients. As
[elsewhere](../adr/0008-write-admissions-safely.md), `1970` does not contradict `1970-05-17`, and a missing date is no
contradiction. The ADR lists [every reason to
refuse](../adr/0026-merge-patients-with-the-servers-operation.md#when-carebridge-refuses) and [what the server cannot
merge](../adr/0026-merge-patients-with-the-servers-operation.md#what-the-server-cannot-merge).

## Later messages with the retired number

| Part of the message | Effect |
|---|---|
| Visit, orders and results | Used for the survivor |
| The patient's own data | Not used |
| Birth date | Checked against the survivor |

The message has the warning `RETIRED_NUMBER` at PID-3.

## Example

Ada M Example from [the admission](../../fixtures/hl7/adt-a01-admission.hl7) has the record number 12345. Later somebody
registers her again as 67890, with [`adt-a01-second-record.hl7`](../../fixtures/hl7/adt-a01-second-record.hl7) and the
visit V9004. [`adt-a40-merge.hl7`](../../fixtures/hl7/adt-a40-merge.hl7) corrects that:

```text
MSH|^~\&|ADT1|HOSP_A|CAREBRIDGE|CB|20261221110000||ADT^A40^ADT_A39|MSG00010|P|2.5.1
EVN||20261221110000
PID|1||12345^^^HOSP_A^MR||Married^Ada^M^^^^L||19700517|F
MRG|67890^^^HOSP_A^MR
```

This is what changes on the two patients, without the types of the identifiers. The FHIR server assigns the resource
IDs, so they will differ:

```json
{
  "resourceType": "Patient",
  "id": "1000",
  "identifier": [
    { "system": "https://hospital-a.example/mrn", "value": "12345" },
    { "use": "old", "system": "https://hospital-a.example/mrn", "value": "67890" }
  ],
  "link": [{ "other": { "reference": "Patient/1002" }, "type": "replaces" }]
}
```

```json
{
  "resourceType": "Patient",
  "id": "1002",
  "active": false,
  "identifier": [{ "system": "https://hospital-a.example/mrn", "value": "67890" }],
  "link": [{ "other": { "reference": "Patient/1000" }, "type": "replaced-by" }]
}
```

The visit V9004 now refers to `Patient/1000`. The name in the A40 is not used.

The [merge walkthrough](../merge-walkthrough.md) sends these messages, and shows the answers and what the operator UI
makes of the two records.
