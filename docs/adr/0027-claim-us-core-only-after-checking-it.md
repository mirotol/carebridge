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
The tests also check against 9.0.0, the current version, so that a later change does not come as a surprise.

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
| `Encounter` | [`us-core-encounter`](https://hl7.org/fhir/us/core/STU6.1/StructureDefinition-us-core-encounter.html) |
| `DiagnosticReport` | [`us-core-diagnosticreport-lab`](https://hl7.org/fhir/us/core/STU6.1/StructureDefinition-us-core-diagnosticreport-lab.html), if it has the category `LAB` |
| `Observation` | [`us-core-observation-lab`](https://hl7.org/fhir/us/core/STU6.1/StructureDefinition-us-core-observation-lab.html), if it has the category `laboratory` |

- **A value that the profile demands but nobody has sent** is [marked as missing](0028-say-that-a-value-is-missing.md),
  as US Core asks. Such a resource follows the profile.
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
- **A value outside an extensible list is no error.** FHIR has [two strict kinds of
  list](https://hl7.org/fhir/R4/terminologies.html#strength): a code *must* be from a required one, and from an
  extensible one only if a code there fits. The validator cannot judge what fits, and only warns. But for a plain text,
  which in the four profiles is only the state of an address, it adds an error: "unknown code". CareBridge ignores this
  one error where the validator also gives its warning about an extensible list, and tells both by their message IDs. A
  code that must be from its list, or that does not exist in the code system it names, still counts.
- **Taking a claim back** depends on the server. HAPI replaces the profiles of a resource on an update, but keeps its
  tags. Its documentation says this only [about the
  tags](https://hapifhir.io/hapi-fhir/docs/server_plain/rest_operations.html), so `LabResultsWriterIntegrationTest`
  checks it with the real server.

## After a merge

[The FHIR server merges two patients by itself](0026-merge-patients-with-the-servers-operation.md), so nobody checks what
it writes. The visits, reports and results that it moves only get another patient, and the retired record only a link
and `active: false`. Their claims stay true.

**The survivor can get a false claim.** The server also copies every identifier of the retired record, and [US Core
demands](https://hl7.org/fhir/us/core/STU6.1/StructureDefinition-us-core-patient.html) a `system` and a `value` in each.
CareBridge writes no others, but another system may have. So CareBridge reads the survivor again after the merge. If
they claim the profile and break it, the claim is taken back, with the warning `PROFILE_NOT_MET` at PID.

- Nothing else is changed, and nobody gets a claim in this way.
- If this last step fails, the message is tried again like any other. The next attempt sees that the merge is done, and
  checks the claim again.
- For a moment, and in the older version that the server keeps, the false claim is there.

## The proof

`UsCoreIntegrationTest` sends every example message over HTTP to CareBridge with a real FHIR server. It then reads back
every version of every patient, visit, report and result, and checks each one against the official packages of 6.1.0
and 9.0.0. The examples have no pending, cancelled or withdrawn results and no missing names, so it makes those from
them. It looks in both directions: what our messages write has the claim, and what has a claim follows the profile. A
report from radiology and one without its times must have none.

It uses the same validator library and [lists of
codes](0030-store-race-and-ethnicity-without-showing-them.md#the-lists-for-the-check) as CareBridge, but none of
CareBridge's own rules about which errors count. So it would not notice a mistake in the library.

## Consequences

- **This is a claim about resources, not about CareBridge.** A system that supports US Core must [be able to
  fill](https://hl7.org/fhir/us/core/STU6.1/general-requirements.html) every element that the guide marks as mandatory
  or Must Support, and offer its searches. CareBridge does not.
- The validator has no list of LOINC codes, so a wrong one does not cost the claim.
- **A pass does not prove that the best code was used.** If a code in an extensible list fits, the profile wants that
  code. For a US address with the state written in full, such as `New York`, it wants `NY`. CareBridge cannot check that:
  it keeps the state as sent, and the patient has the claim although they do not follow the profile there. The same
  goes for every other extensible list, such as the one for the type of a visit. The package of 9.0.0 does not even
  contain the list of states.
- **Race, ethnicity and birth sex.** The package only refers to the lists of codes for these, so CareBridge [adds
  them](0030-store-race-and-ethnicity-without-showing-them.md#the-lists-for-the-check). A right code from another system
  no longer costs the claim, and a wrong one does.
- If the FHIR server writes a resource but its answer is lost, the next attempt finds nothing to change, and the warning
  is lost.
- If another system changes a resource on the FHIR server, its claim can become false, and stays until CareBridge writes
  the resource again.
