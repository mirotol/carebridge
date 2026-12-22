# 28. Say that a value is missing

Accepted, December 2026

## Context

[US Core](0027-claim-us-core-only-after-checking-it.md) demands some values that a message may not have. A visit must
have a type, a patient must have a name and a gender, and a lab result must have a value. Base FHIR demands none of
them.

US Core also says [what to do if such a value is
missing](https://hl7.org/fhir/us/core/STU6.1/general-requirements.html#missing-data): the resource has to be written with
a placeholder that says so. Guessing is not an option, and neither is leaving the value out without a word.

## Decision

**CareBridge writes a placeholder where US Core demands a value and nobody has sent one.**

| Missing | What is written | Warning |
|---|---|---|
| Name (PID-5) | A name with only the extension [`data-absent-reason`](https://hl7.org/fhir/R4/extension-data-absent-reason.html), `unknown` | `MISSING_VALUE` at PID-5 |
| Gender (PID-8) | [`unknown`](https://hl7.org/fhir/R4/valueset-administrative-gender.html), which the codes for the gender have themselves | `MISSING_VALUE` at PID-8 |
| Type of the visit (PV1-4) | The code `unknown` from [`data-absent-reason`](https://hl7.org/fhir/R4/codesystem-data-absent-reason.html) | None |
| Value of a lab result (OBX-5) | `Observation.dataAbsentReason`, with a code from the same list | None |

**A placeholder never takes the place of something that is known.**

- A message that does not mention a value changes nothing about it. A real value always replaces the placeholder. `""`
  removes the value, and the placeholder comes back.
- A patient who has another name, such as a maiden name, needs no placeholder.
- A reason that another system gave, such as "declined to answer", says more than ours and stays. For a result, it stays
  until there is a value or another abnormal flag.

**Only a resource that the message changes gets one.** So a repeated message makes no new version, and resources from
before this decision get the placeholder when a message next changes them.

**A warning comes only when a value becomes unknown**, not with every message until somebody sends it. A code for the
gender that CareBridge does not know has a warning already, and does not get a second one. There is none for the type of
a visit, because it is often empty, and the same warning on nearly every admission would hide the ones that matter.

### Why a result has no value

| Result | Code | Why |
|---|---|---|
| Pending (`I`) | `temp-unknown` | HL7 v2 says "results pending", and FHIR says "There is reason to expect (from the workflow) that the value may become known" |
| Cancelled (`X`) | `unknown` | HL7 v2 says "cannot be obtained". That may mean that the test was not done, so `not-performed`, or that it failed. We cannot tell |
| Only an abnormal flag | `unknown` | The flag does not say why the value was left out |

The [v2-to-FHIR guide](https://hl7.org/fhir/uv/v2mappings/ConceptMap-segment-obx-to-observation.html) gives a reason only
for `N` (not asked), which CareBridge rejects. So these codes are our choice.

- FHIR allows a reason [only without a value](https://hl7.org/fhir/R4/observation.html#invs) (rule `obs-6`). It
  disappears when the value comes. Otherwise every result that was pending would break base FHIR and stop its message.
- A withdrawn result keeps what it said, a value as well as a reason. Only if it has neither does it get `unknown`.
- A result whose parts have the values needs no reason. CareBridge writes no such results, but another system may.

## Consequences

- **`unknown` as a gender has two meanings now**: the sender said so, or nobody has said anything. US Core leaves no
  other choice, because it demands one of the codes and that is the only one that fits. The warning on the message
  keeps the difference.
- The operator UI shows a missing name, type or value in words, and never the code or an empty name. An unknown gender
  is shown as "Unknown", whoever said so.
- If the FHIR server writes the patient but its answer is lost, the next attempt finds nothing to change, and the
  warning is lost. The same is true for the [other warnings about what was
  written](0027-claim-us-core-only-after-checking-it.md#consequences).
- A [merge](0026-merge-patients-with-the-servers-operation.md) does not fill in a placeholder. If only the retired record
  has a name, the survivor's stays unknown until the next update. HL7 asks for an update if other data have changed.
- The example for a missing name in US Core 6.1.0 has the address of the code system where the address of the extension
  belongs. CareBridge uses the one from FHIR, which the rule of the profile checks too.
