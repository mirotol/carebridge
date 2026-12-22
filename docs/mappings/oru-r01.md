# ORU^R01 (lab results) to FHIR R4

How an HL7 v2.5.1 message with lab results becomes FHIR `DiagnosticReport` and `Observation` resources.

The mapping follows HL7's [v2-to-FHIR guide](https://hl7.org/fhir/uv/v2mappings/): the segment maps for
[OBR](https://hl7.org/fhir/uv/v2mappings/ConceptMap-segment-obr-to-diagnosticreport.html) and
[OBX](https://hl7.org/fhir/uv/v2mappings/ConceptMap-segment-obx-to-observation.html), and the maps for single code
tables that are linked below. Differences are listed [below](#differences-from-the-official-guide).

A message is about one patient. Each order (OBR) becomes one `DiagnosticReport`, and each result (OBX) one
`Observation` that the report refers to. If one result cannot be used, the whole message is rejected: a report that
silently lacks a result could mislead a doctor. Problems are reported all at once. `OBX[3]-5` means field 5 of the
third OBX segment, counted through the whole message.

## Fields

| HL7 v2 | Meaning | FHIR | If missing | If not usable |
|---|---|---|---|---|
| PID-3 | Medical record number | finds the `Patient` | Rejected | Rejected |
| PID-7 | Birth date | only checks that it is the same patient | Not checked | Rejected |
| PV1-19 | Visit number | finds the `Encounter` | No link | Warning, no link. [See below](#finding-what-exists) |
| OBR-3 or ORC-3 | Filler order number | `DiagnosticReport.identifier` | Rejected | Rejected |
| OBR-4 | What was ordered | `DiagnosticReport.code` | Rejected | [See codes](#codes) |
| OBR-7, OBR-8 | Start and end of the observation | `DiagnosticReport.effective[x]` | Kept | Rejected |
| OBR-22 | Time of the report | `DiagnosticReport.issued` | Kept | Rejected; warning if it has no seconds |
| OBR-24 | Service section | `DiagnosticReport.category`, [with `LAB`](#codes) | Kept, or `LAB` | Warning, as if missing |
| OBR-25 | Status of the order's results | `DiagnosticReport.status`, [with rules](#status-of-the-report) | Rejected | Rejected |
| OBX-2, OBX-5 | Value and its type | `Observation.value[x]` | [See values](#values) | Rejected |
| OBX-3 | The test | `Observation.code` | Rejected | [See codes](#codes) |
| OBX-4 | Sub-ID | part of `Observation.identifier` | Same as `1` | Rejected |
| OBX-6 | Unit | `Quantity.unit`, `system` and `code` | No unit | [See units](#units) |
| OBX-7 | Reference range | `Observation.referenceRange.text` | [See values](#values) | Rejected |
| OBX-8 | Abnormal flags | `Observation.interpretation` | [See values](#values) | Warning, left out |
| OBX-11 | Status of the result | `Observation.status`, [with rules](#corrections) | Rejected | Rejected |
| OBX-14 | Time of the observation | `Observation.effective[x]` | Time of the order | Rejected |

"Kept" means that an existing value stays as it was, and that a new resource is created without one. An
[empty field and `""`](adt-a01.md#empty-fields) have the same meaning as in an admission.

The patient and the visit are never changed. A laboratory reports results and does not decide who a patient is, so a
name or an address in PID is ignored.

### What is ignored

| HL7 v2 | Note |
|---|---|
| NTE (comments) | With a warning, because a comment can change how a result should be read |
| SPM (specimen) | No warning |
| Doctors (PV1, ORC, OBR) | No warning |
| OBX-17 (method), OBX-23 to OBX-25 (performing laboratory) | No warning |
| Everything else that is not in the table above | No warning |

The original message is stored unchanged, so nothing is lost.

## Identifiers

| HL7 v2 | FHIR |
|---|---|
| `L26-1001^LAB1` in OBR-3 | `https://hospital-a.example/lab1/order` and `L26-1001`, type `FILL` |
| `2951-2^Sodium^LN` in OBX-3 of that order | `https://hospital-a.example/lab1/result` and `L26-1001/LN/2951-2/1` |

**Orders.** The number is taken from OBR-3 or ORC-3. If both are there, they must agree. The assigning authority must
be configured, and a number may occur only once in a message.

**Results.** HL7 v2.5.1 has no field with an identifier for a single result, but a correction has to find the result
that it corrects. So CareBridge makes one from:

1. the filler order number,
2. the name of the code system and the first code in OBX-3,
3. the sub-ID in OBX-4. An empty one counts as `1`, as the
   [standard](https://www.hl7.eu/HL7v2x/v251/std251/ch07.html) says.

The parts are joined with `/`, and special characters within a part are percent-encoded, so that two different results
never get the same identifier. The text of OBX-3 is not used, because a laboratory may change it. If OBX-3 has text
but no code, the message is rejected. An identifier can have 200 characters, because the FHIR server compares no more.

## Finding what exists

The patient, the visit, the reports and the results are found by their identifiers. New results are added to a report
that exists, and results that the message does not mention stay as they are.

| On the FHIR server | What happens |
|---|---|
| No patient has the record number | The message becomes `FAILED`, and nobody is created: a wrong birth date from the laboratory would later block the real admission. Once the admission has arrived, a person can retry the message |
| Several patients have the record number, or the patient has another birth date | Rejected |
| The visit belongs to another patient | Rejected |
| No visit has the visit number, or several have | Written without a link to a visit, with a warning. A link that exists stays |
| A report or a result belongs to another patient, or is there more than once | Rejected |

All reports and results of a message are written in [one guarded transaction](../adr/0008-write-admissions-safely.md), so
either all of them arrive or none. Writing the same message again changes nothing.

## Corrections

Somebody may have treated the patient because of a result. So once a result is final, only a correction may change it,
and everybody can see that it was corrected. The old value stays in the
[history](https://hl7.org/fhir/R4/http.html#history) of the `Observation` on the FHIR server. If one result of a message
is refused, the whole message is rejected with the issue `CONFLICTING_RESULT`, which says what to send instead.

The rules come from HL7 v2.5.1, [section 7.4.2.11 and table 0085](https://www.hl7.eu/HL7v2x/v251/std251/ch07.html). It
says of `F`: "Can only be changed with a corrected result". What the standard leaves open is marked as our choice.

A row is the status that the result has on the FHIR server, and a column is OBX-11 in the message:

| Before | `F` | `C` | `P`, `R`, `S` | `I` | `X` | `D`, `W` |
|---|---|---|---|---|---|---|
| No such result | `final` | `corrected` ⚠ | `preliminary` | `registered` | `cancelled` | Nothing is created ⚠ |
| `registered` | `final` | `corrected` ⚠ | `preliminary` | `registered` | `cancelled` | `entered-in-error` |
| `preliminary` | `final` | `corrected` ⚠ | `preliminary` | **Refused** | `cancelled` | `entered-in-error` |
| `cancelled` | `final` | `corrected` ⚠ | `preliminary` | `registered` | `cancelled` | `entered-in-error` |
| `final`, `corrected`, `amended` | Same content: the status stays. Other content: **refused** | `corrected` | **Refused** | **Refused** | **Refused** | `entered-in-error` |
| `entered-in-error` | `corrected` | `corrected` | `preliminary` | Stays withdrawn ⚠ | Stays withdrawn ⚠ | `entered-in-error` |

⚠ is a warning, and the message is used. `UNKNOWN_RESULT` means that CareBridge never had what the message corrects or
withdraws, so it may be missing in other places too. `CONFLICTING_STATUS` means that a status was not used as sent.

- **Content** is the value with its unit, the abnormal flags, the reference range and the time of the observation.
  Leaving out the flag or the range counts as other content, and so does `5.1` instead of `5.10`. Another spelling of
  the test's name does not.
- **A withdrawn result** (`D`, `W`) keeps everything that it said, as evidence, also if the message has another value or
  `""` in OBX-5.
- **A replacement after a withdrawal** becomes `corrected` even if it is sent as `F` (our choice). The standard calls it
  "a replacement (corrected) result", and `final` would hide that there was a wrong one. `I` and `X` bring no
  replacement, so the result stays withdrawn (our choice).
- **A cancelled result** (`X`) has no value. A preliminary one is removed, and if the message has a value too, it is
  left out with a warning.
- **A flag without a value** cannot take the place of a result that has a value, because an empty OBX-5 does not say
  that the value is gone (our choice). The message is rejected. `""` in OBX-5 says so.
- **Any other status**, such as `unknown`, does not come from CareBridge. Such a result is protected like a final one
  (our choice).

### Status of the report

OBR-25 alone is not enough, because it would sometimes say less than is known. CareBridge uses the first rule that fits.
"Its results" are all results of the report as they are after the message, also those that the message does not mention.

| | Situation | `DiagnosticReport.status` |
|---|---|---|
| 1 | All of its results are withdrawn | `entered-in-error`, [as FHIR asks](https://hl7.org/fhir/R4/diagnosticreport.html) |
| 2 | OBR-25 is `X`, but the report or one of its results is final | **Refused**, with the issue `CONFLICTING_RESULT` (our choice) |
| 3 | OBR-25 is `X` | `cancelled` |
| 4 | OBR-25 is neither `F` nor `C`, and the report has never been final or was withdrawn | As OBR-25 says. But `partial` and `preliminary` do not go back to `registered` ⚠ |
| 5 | OBR-25 is `C`, or the report is `corrected` or was withdrawn, or one of its results is corrected or withdrawn | `corrected`, even if OBR-25 is `F` |
| 6 | The report has never been final, and one of its results is `registered` or `preliminary` | `partial` ⚠ (our choice) |
| 7 | The report has never been final | `final` |
| 8 | The time of a final report changes without a correction | `amended` (our choice) |
| 9 | A `final` report gets a new result, or one that was not final changes | `appended` (our choice) |
| 10 | Otherwise | Stays `final`, `appended` or `amended` |

- **A final report never goes back** to a status that is not final. If OBR-25 is for example `P`, because the laboratory
  added a test, rules 5 and 8 to 10 decide and there is a warning.
- **OBR-25 is `F`, but a result is not final yet.** Laboratories do send this, so it is no reason to reject the results.
  But FHIR says that "a report should not be final until all the individual data items reported with it are final or
  appended", so the report waits as `partial`, with a warning. If it has been final before or has a correction, only the
  warning remains.
- **`appended`** means that new content was added and the existing content is unchanged, according to the
  [FHIR definition](https://hl7.org/fhir/R4/valueset-diagnostic-report-status.html). HL7 v2 has no such status.
- If a message only withdraws results that do not exist, no report is created either.
- If CareBridge does not have the report that `C` corrects, there is a warning, unless one of its results already has
  one.

## Values

| OBX-2 | Example for OBX-5 | `Observation.value[x]` |
|---|---|---|
| `NM` | `5.10` | `Quantity` with `5.10`. Every digit is kept, because `5.10` is more precise than `5.1` |
| `SN` | `>^100` | `Quantity` with the comparator `>`. Also `<`, `<=` and `>=` |
| `SN` | `^1^:^160` or `^1^/^160` | `Ratio` |
| `SN` | `^10^-^20` | `Range` |
| `SN` | `^2^+` or `<>^5` | `string` with `2+` or `<>5`, because FHIR cannot express these as numbers |
| `ST`, `TX`, `FT` | `clear` | `string` |
| `CE`, `CWE` | `NEG^Negative^L` | `CodeableConcept` |

- Any other type, and any other combination in `SN`, is rejected. So is more than one value, except for text.
- **Text** may have several lines: repeated values, or several OBX with the same test and sub-ID. Only the first OBX
  has to have a status and the other fields. If a later one has them too, they must be the same. Any other test that
  occurs twice in an order with the same sub-ID is rejected.
- In text, `\.br\` and `\.sp\` start a new line. Other formatting commands are kept as they are, with a warning.
- A separator that the sender forgot to escape, as in `10^9`, is rejected. The rest would otherwise be lost.
- The value, the abnormal flags and the reference range belong together. If a message brings a new value or flag, it
  replaces all three, so that an old flag never stands next to a new value. If it brings neither, all three stay, and a
  reference range alone is not used. `""` in OBX-5 clears only the value.
- With the status `F`, `C`, `P`, `R` or `S` there must be a value or a known abnormal flag. With `I`, `X`, `D` and `W`
  there may be none.
- [Corrections](#corrections) describes when a message may replace a result at all.

### Results without a value

[US Core](#us-core) demands a reason if there is no value. CareBridge writes one of two codes from
[data-absent-reason](https://hl7.org/fhir/R4/codesystem-data-absent-reason.html) to `Observation.dataAbsentReason`,
without a warning:

| Result | Code (our choice) |
|---|---|
| Pending (`I`) | `temp-unknown` |
| Cancelled (`X`), or with only an abnormal flag | `unknown` |

- The reason disappears when there is a value, because [FHIR allows only one of the
  two](https://hl7.org/fhir/R4/observation.html#invs) (rule `obs-6`). It comes back if `""` removes the value.
- A withdrawn result keeps its value or its reason. If it has neither, it gets `unknown`.
- A reason from another system stays until there is a value or another abnormal flag.
- A message that changes nothing else does not add a reason to a result from before.

[ADR 28](../adr/0028-say-that-a-value-is-missing.md) explains the codes.

### Units

| OBX-6 | `Quantity` |
|---|---|
| `mmol/L^^UCUM` | `unit`, `system` `http://unitsofmeasure.org` and `code` |
| `MMOL/L^^UCUM` | `unit` only and a warning, because this is not valid [UCUM](https://ucum.org/ucum) |
| `mmol/L` | `unit` only, because HL7 v2.5.1 then means another list of units (ISO+) |

A text or a code with a unit is rejected, because FHIR has no place for the unit there, and without it `5 mg/dL` would
become `5`. So is a ratio with a unit, because nobody can tell which of its numbers the unit belongs to.

## Codes

OBR-4, OBX-3 and coded values can each have a code and an alternate code. A code is used only if its code system is
known:

| Name in the message | `Coding.system` |
|---|---|
| `LN` | `http://loinc.org` |
| `UCUM` | `http://unitsofmeasure.org`, for units only |
| A name that is configured for the source, such as `L` | The configured URI, such as `https://hospital-a.example/lab1/code` |
| Any other | None. The code is left out with a warning and only the text stays. Rejected if there is no text either |

CareBridge does not check whether a LOINC code exists. A code with a tab or several spaces in a row is rejected, because
[FHIR does not allow it](https://hl7.org/fhir/R4/datatypes.html#code).

**OBR-25, status of the report** ([map for table
0123](https://hl7.org/fhir/uv/v2mappings/ConceptMap-table-hl70123-queries-to-diagnostic-report-status.html))

| HL7 v2 | `DiagnosticReport.status` |
|---|---|
| `O` Order received, `I` Specimen received, `S` Procedure scheduled | `registered` |
| `A` Some results available | `partial` (our choice) |
| `R` Results stored, not verified | `partial` |
| `P` Preliminary | `preliminary` |
| `F` Final | `final` |
| `C` Corrected | `corrected` |
| `X` Order cancelled | `cancelled` |
| `Y`, `Z` | Rejected. They are only for answers to a query |

**OBX-11, status of a result**
([map for table 0085](https://hl7.org/fhir/uv/v2mappings/ConceptMap-table-hl70085-to-observation-status.html))

| HL7 v2 | `Observation.status` |
|---|---|
| `F` Final | `final` |
| `P` Preliminary | `preliminary` |
| `R` Not verified, `S` Partial | `preliminary` (our choice) |
| `I` Specimen in the laboratory, results pending | `registered` (our choice) |
| `C` Corrected | `corrected` |
| `D` Deleted, `W` Wrong, for example the wrong patient | `entered-in-error` |
| `X` Cannot be obtained | `cancelled` |
| `N`, `O`, `U` | Rejected, because no FHIR status fits |

"Our choice" means that the official map has nothing for the code, but the definition of the FHIR status
([report](https://hl7.org/fhir/R4/codesystem-diagnostic-report-status.html),
[observation](https://hl7.org/fhir/R4/codesystem-observation-status.html)) fits it. The official map for table 0085 also
contains `A`, `B` and `V`. They are not in version 2.5.1, so they are rejected.

**OBX-8, abnormal flags** ([map for table
0078](https://hl7.org/fhir/uv/v2mappings/ConceptMap-table-hl70078-to-v3-observationinterpretation.html)): the codes of
the map, such as `H`, `LL` and `N`, stay the same and get the system
[v3-ObservationInterpretation](http://terminology.hl7.org/CodeSystem/v3-ObservationInterpretation).

**OBR-24, service section** ([map for table
0074](https://hl7.org/fhir/uv/v2mappings/ConceptMap-table-hl70074-to-v2-0074.html)): the codes stay the same, with the
system [v2-0074](http://terminology.hl7.org/CodeSystem/v2-0074).

- **A section of a laboratory**, such as `CH`: the report also gets `LAB` from the same system, because [US
  Core](#us-core) looks for that code. The section stays, because it says more.
- **Another service**, such as `RAD` for radiology: the report gets only that code.
- **No code that can be used**: a new report gets `LAB`. A report that exists keeps what it has, and gets `LAB` if that
  is a section of a laboratory.

FHIR does not say which sections belong to a laboratory. [The
list](../../backend/src/main/java/io/github/mirotol/carebridge/mapping/ServiceSectionCodes.java) is our choice.

Observations get the category [`laboratory`](https://hl7.org/fhir/R4/codesystem-observation-category.html), unless
OBR-24 names another kind of service. Base FHIR requires no category, but US Core does.

## US Core

Reports and results from a laboratory should follow two profiles of [US Core
6.1.0](https://hl7.org/fhir/us/core/STU6.1/), and then say so in `meta.profile`:
[`us-core-diagnosticreport-lab`](https://hl7.org/fhir/us/core/STU6.1/StructureDefinition-us-core-diagnosticreport-lab.html)
and [`us-core-observation-lab`](https://hl7.org/fhir/us/core/STU6.1/StructureDefinition-us-core-observation-lab.html).
CareBridge checks each of them before it writes it. One that breaks only its profile is written without that claim, with
the warning `PROFILE_NOT_MET` at its OBR or OBX. [ADR 27](../adr/0027-claim-us-core-only-after-checking-it.md) says why.

This rule comes from the profile, not from base FHIR, and a message can break it:

| Rule | Broken by |
|---|---|
| A report that is `partial`, `preliminary`, `final`, `corrected`, `amended` or `appended` has a time of the observation and a time of the report | Neither OBR-7 nor OBR-8, or no OBR-22 that is exact to the second |

A message cannot break the other one: a result has a value, or [a reason why there is
none](#results-without-a-value).

A report from another service claims neither profile, and nor do its results.

## Dates and times

Times are translated [as in an admission](adt-a01.md#dates-and-times), with the time zone of the source. In addition:

- OBR-7 alone gives `effectiveDateTime`. With OBR-8 it gives `effectivePeriod`. The end must not be before the start,
  and both must be equally precise, or nobody could tell.
- A result without OBX-14 gets the time of its order. If that has none either, there is a warning.
- `DiagnosticReport.issued` must be [exact to the second](https://hl7.org/fhir/R4/datatypes.html#instant). If OBR-22
  has no seconds, it is left out with a warning.

## Messages that are rejected as a whole

| Situation | Reported at |
|---|---|
| Results for more than one patient | PID |
| No order, or an ORC without its OBR | OBR |
| A segment in a place where the standard does not allow it. Local segments, whose names start with `Z`, are ignored | MSH |
| A result after the specimen segment (SPM), because it describes the specimen | OBX |
| The message continues in another one, or is such a continuation (DSC or MSH-14) | MSH-14 |

## Example

[`oru-r01-electrolytes.hl7`](../../fixtures/hl7/oru-r01-electrolytes.hl7), shown with one segment on each line:

```text
MSH|^~\&|LAB1|HOSP_A|CAREBRIDGE|CB|20261219104500||ORU^R01^ORU_R01|LAB00001|P|2.5.1
PID|1||12345^^^HOSP_A^MR||Example^Ada^M^^^^L||19700517|F
PV1|1|I|ICU^101^A||||||||||||||||V9001^^^HOSP_A^VN
ORC|RE||L26-1001^LAB1
OBR|1||L26-1001^LAB1|24326-1^Electrolytes panel^LN|||202612190905|||||||||||||||20261219104000||CH|F
OBX|1|NM|2951-2^Sodium^LN||139|mmol/L^^UCUM|136-145|N|||F
OBX|2|NM|2823-3^Potassium^LN||5.30|mmol/L^^UCUM|3.50-5.10|H|||F
OBX|3|NM|2075-0^Chloride^LN||103|mmol/L^^UCUM|98-107|N|||F
OBX|4|NM|2028-9^Carbon dioxide^LN||24|mmol/L^^UCUM|22-29|N|||F
```

The order becomes:

```json
{
  "resourceType": "DiagnosticReport",
  "meta": { "profile": ["http://hl7.org/fhir/us/core/StructureDefinition/us-core-diagnosticreport-lab"] },
  "identifier": [
    {
      "type": {
        "coding": [{ "system": "http://terminology.hl7.org/CodeSystem/v2-0203", "code": "FILL" }],
        "text": "Filler order number"
      },
      "system": "https://hospital-a.example/lab1/order",
      "value": "L26-1001"
    }
  ],
  "status": "final",
  "category": [
    {
      "coding": [{ "system": "http://terminology.hl7.org/CodeSystem/v2-0074", "code": "CH", "display": "Chemistry" }]
    },
    {
      "coding": [{ "system": "http://terminology.hl7.org/CodeSystem/v2-0074", "code": "LAB", "display": "Laboratory" }]
    }
  ],
  "code": {
    "coding": [{ "system": "http://loinc.org", "code": "24326-1", "display": "Electrolytes panel" }],
    "text": "Electrolytes panel"
  },
  "subject": { "reference": "Patient/1000" },
  "encounter": { "reference": "Encounter/1001" },
  "effectiveDateTime": "2026-12-19T09:05:00-05:00",
  "issued": "2026-12-19T10:40:00-05:00",
  "result": [
    { "reference": "Observation/1002" },
    { "reference": "Observation/1003" },
    { "reference": "Observation/1004" },
    { "reference": "Observation/1005" }
  ]
}
```

and the second result becomes:

```json
{
  "resourceType": "Observation",
  "meta": { "profile": ["http://hl7.org/fhir/us/core/StructureDefinition/us-core-observation-lab"] },
  "identifier": [{ "system": "https://hospital-a.example/lab1/result", "value": "L26-1001/LN/2823-3/1" }],
  "status": "final",
  "category": [
    {
      "coding": [
        {
          "system": "http://terminology.hl7.org/CodeSystem/observation-category",
          "code": "laboratory",
          "display": "Laboratory"
        }
      ]
    }
  ],
  "code": {
    "coding": [{ "system": "http://loinc.org", "code": "2823-3", "display": "Potassium" }],
    "text": "Potassium"
  },
  "subject": { "reference": "Patient/1000" },
  "encounter": { "reference": "Encounter/1001" },
  "effectiveDateTime": "2026-12-19T09:05:00-05:00",
  "valueQuantity": { "value": 5.30, "unit": "mmol/L", "system": "http://unitsofmeasure.org", "code": "mmol/L" },
  "interpretation": [
    {
      "coding": [
        {
          "system": "http://terminology.hl7.org/CodeSystem/v3-ObservationInterpretation",
          "code": "H",
          "display": "High"
        }
      ]
    }
  ],
  "referenceRange": [{ "text": "3.50-5.10" }]
}
```

The FHIR server assigns the resource IDs, so `Patient/1000` and the others stand for any ID.
[`oru-r01-other-value-types.hl7`](../../fixtures/hl7/oru-r01-other-value-types.hl7) shows a titer, a value with a
comparator, a coded value and a text over two segments.

[`oru-r01-electrolytes-correction.hl7`](../../fixtures/hl7/oru-r01-electrolytes-correction.hl7) corrects the potassium
to 4.30. That result and the report become `corrected`, and the other three results stay as they are.

## Differences from the official guide

- **Category of a report:** `LAB` is added to the section of a laboratory, for US Core.
- **Identifier of a result:** made by CareBridge, as described above. The guide keeps OBX-4 in an extension.
- **Units:** the guide copies the code and its system. CareBridge uses only valid UCUM as a code.
- **Reference range:** kept as text. The guide allows to split it into numbers too, but laboratories write it in many
  ways.
- **Ratios and ranges with a comparator:** rejected. The guide drops the comparator of a range.
- **Ratios with a unit:** rejected. The guide gives the unit to both numbers, although it may belong to one of them
  only.
- **Time of a result:** taken from the order if OBX-14 is empty. The guide leaves it out.
- **Tests that were not asked for:** rejected. For `N` the guide names a reason for the missing value, but no status,
  which FHIR requires.
- **Results without a value:** CareBridge gives [a reason](#results-without-a-value). The guide does so only for `N`.
- **Cancelled results:** for `X` the guide also keeps the v2 code in an extension. CareBridge does not.
- **Other resources:** the guide also creates a `ServiceRequest`, `Specimen`, `Practitioner` and others. CareBridge
  creates only reports and observations.

## Known limits

- CareBridge does not check whether a LOINC code exists, so a report or result with a wrong one still claims its US Core
  profile.
- If a withdrawn result is replaced by a preliminary one (`P`), and that one becomes final (`F`), the result ends as
  `final`. Only its history on the FHIR server then shows that there was a wrong one. The same is true for a report that
  was withdrawn as a whole, if OBR-25 is `P` and then `F`.
- The HL7 library drops a backslash that is not part of an escape sequence, so `c:\temp` becomes `c:temp`.
- Orders that belong to another result (OBR-26 and OBR-29), such as a test of resistance after a culture, are not
  linked to it.
- If the FHIR server writes a correction whose original is missing, but its answer is lost, the next attempt finds the
  correction there. The warning about the missing original is then lost too.
- FHIR asks that a withdrawn report says so in its conclusion and its narrative. CareBridge writes neither, and does not
  change them if another system did.
- CareBridge decides about a report with the results that it has just read. If another system changes a result that the
  message does not mention at the same moment, the status of the report can be outdated until the next message.
