# 27. Claim US Core only after checking it

Accepted, December 2026

## Context

Base FHIR lets almost everything be left out. A profile is a stricter set of rules for one type of resource, and
[US Core](https://hl7.org/fhir/us/core/STU6.1/) is the set that health systems in the US share. A resource says in
`meta.profile` which profiles it follows. FHIR calls this
[an assertion](https://hl7.org/fhir/R4/resource.html#Meta), so a reader may rely on it.

Until now, CareBridge checked base FHIR only and claimed nothing.

## Decision

**CareBridge follows US Core 6.1.0.** It is a version that [the US
regulation](https://www.ecfr.gov/current/title-45/subtitle-A/subchapter-D/part-170/subpart-B/section-170.215) names.
The tests also check the lab results against 9.0.0, the current version, so that a later change does not come as a
surprise.

**Every resource is checked before it is written, and claims its profile only if it passes.**

| What the check finds | What happens |
|---|---|
| It follows base FHIR and its profile | Written, with the claim |
| It follows base FHIR, but breaks its profile | Written **without the claim**, with the warning `PROFILE_NOT_MET` |
| It breaks base FHIR | Nothing of the message is written, as before |

A lab result must not be lost because of a profile. The warning says where the resource breaks the profile, and never
quotes a value.

| Resource | Profile |
|---|---|
| `Patient` | [`us-core-patient`](https://hl7.org/fhir/us/core/STU6.1/StructureDefinition-us-core-patient.html) |
| `Encounter` | [`us-core-encounter`](https://hl7.org/fhir/us/core/STU6.1/StructureDefinition-us-core-encounter.html), if it has a type |
| `DiagnosticReport` | [`us-core-diagnosticreport-lab`](https://hl7.org/fhir/us/core/STU6.1/StructureDefinition-us-core-diagnosticreport-lab.html), if it has the category `LAB` |
| `Observation` | [`us-core-observation-lab`](https://hl7.org/fhir/us/core/STU6.1/StructureDefinition-us-core-observation-lab.html), if it has the category `laboratory` |

- **A visit without a type** has no claim and no warning. The profile demands a type, and most messages have none. The
  same warning on nearly every admission would hide the ones that matter.
- **A report from another service**, such as radiology, claims no laboratory profile. Nor do its results.
- **A claim that is no longer true is taken back** when CareBridge writes the resource. Claims of other profiles belong
  to somebody else and stay.
- **A resource that a message does not change is not written**, so it neither gets nor loses a claim. A repeated message
  makes no new version. Resources from before this decision get the claim when a message next changes them. For a
  report without `LAB`, the next message about it is such a change, because it adds `LAB`.

**The rules come from the official package**, which is [in the
repository](../../backend/src/main/resources/us-core/README.md) with its checksum. A build needs no other server for it,
and always uses the same rules.

## How it is checked

- **One pass is normally enough**, because a profile repeats the rules of base FHIR. Only a resource that fails is
  checked again with base FHIR alone, to see which of the two it breaks.
- **The second check leaves out the US Core package.** Otherwise a US Core extension or profile that another system has
  added could stop a message.
- **The cost.** On a laptop, 1,000 results took 5.5 seconds, and 5.3 with base FHIR alone. If all of them break the
  profile, they take 10.7. The [lease of a message](0010-retry-from-the-database.md) is still long enough.
- **Taking a claim back** depends on the server. HAPI replaces the profiles of a resource on an update, but keeps its
  tags. Its documentation says this only [about the
  tags](https://hapifhir.io/hapi-fhir/docs/server_plain/rest_operations.html), so `LabResultsWriterIntegrationTest`
  checks it with the real server.

## Consequences

- **This is a claim about resources, not about CareBridge.** A system that supports US Core must [be able to
  fill](https://hl7.org/fhir/us/core/STU6.1/general-requirements.html) every element that the guide marks as mandatory
  or Must Support, and offer its searches. CareBridge does not.
- The validator has no list of LOINC codes, so a wrong one does not cost the claim.
- **A result without a value** breaks the profile, which demands a value or a reason why there is none. That is normal
  for a pending or a cancelled test, so each of these gets a warning. CareBridge could write a reason later.
- **Race, ethnicity and birth sex.** With only the package of 6.1.0, the validator refuses correct codes for these too,
  because lists that it needs are not in there. CareBridge does not write these fields yet. But if another system has
  added them, the patient loses the claim, with a warning, although it may be true.
- If the FHIR server writes a resource but its answer is lost, the next attempt finds nothing to change, and the warning
  is lost.
- CareBridge does not check what a [merge](0026-merge-patients-with-the-servers-operation.md) changes, because the FHIR
  server does that by itself. The claims stay as they were.
