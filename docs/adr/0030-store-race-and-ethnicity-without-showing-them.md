# 30. Store race and ethnicity without showing them

Accepted, December 2026

## Context

An admission can say the race (PID-10) and the ethnicity (PID-22) of a patient. CareBridge dropped both until now. US
Core has an extension for each,
[`us-core-race`](https://hl7.org/fhir/us/core/STU6.1/StructureDefinition-us-core-race.html) and
[`us-core-ethnicity`](https://hl7.org/fhir/us/core/STU6.1/StructureDefinition-us-core-ethnicity.html), with codes
of the US Centers for Disease Control and Prevention (CDC) and always a text.

There are two problems:

- Both are sensitive, and nobody who works with CareBridge needs them.
- [The profile check](0027-claim-us-core-only-after-checking-it.md) could not judge them. The package of US Core only
  refers to the lists of codes, so in 6.1.0 the check refused right codes and in 9.0.0 it accepted wrong ones.

## Decision

### Stored, but never shown and never used

**CareBridge writes both to the FHIR server, for other systems, and shows them to nobody.**

| Where | Race and ethnicity |
|---|---|
| The API and the operator UI | Never, also not for a supervisor |
| Logs, warnings, error texts, the audit trail, URLs | Never. A warning names the field, not the value |
| Matching or merging patients, or any other decision | Never |
| **The original message** | **Yes, as before.** CareBridge stores every message unchanged, and [a supervisor can open it](0013-show-patient-data-only-on-request.md). Each time is in the [audit trail](0022-keep-an-append-only-audit-trail.md) |
| The FHIR server | Yes. It has no login of its own, see the [security limits](../../README.md#security-limits) |

### One extension, which the message speaks about as a whole

The rule is [the same as for the gender](0006-change-only-what-the-message-states.md): a field that says nothing
changes nothing, `""` removes, and a new value replaces. A patient can have each extension only once. So unlike [an
address](0029-remember-which-field-a-phone-number-came-from.md), it does not matter who wrote the one that is there:
the last system that says something wins. All other extensions stay.

### What becomes a code, and what only a text

The [v2-to-FHIR guide](https://hl7.org/fhir/uv/v2mappings/ConceptMap-segment-pid-to-patient.html) has no map for these
fields. It says that each country should use its own extension, such as those of US Core. So the rules are ours:

| In the message | Written |
|---|---|
| A category, such as "Asian" | `ombCategory` |
| A detail, such as "Chinese" | `detailed`, without the category that it belongs to |
| "Unknown" (`U` in PID-22) | `ombCategory` with the code `UNK`, which the lists of [6.1.0](https://hl7.org/fhir/us/core/STU6.1/ValueSet-omb-ethnicity-category.html) and 9.0.0 have |
| A code that CareBridge does not know, or from another list | Only its text, with a warning |
| Neither a code that it knows nor a text | Nothing. What is known stays, with a warning |
| All six codes of table 0005 | Five are categories, and "Other Race" is a detail. 6.1.0 allows only five categories, and 9.0.0 six. Both allow "Other Race" in either place, so nothing is lost |
| Ethnicities that contradict each other | Only their texts, with a warning. US Core allows one category, and we cannot tell which one is right |

**The category of a detail is not added.** The CDC's list says that Chinese belongs to Asian, but the sender did not say
Asian. Whoever reads the resource can look it up in the same list.

### The lists for the check

**CareBridge gives the validator the lists.** The US National Library of Medicine publishes them, but we do not copy
its files:

| Source | Licence | Used |
|---|---|---|
| The Library's lists (package `us.nlm.vsac`) | The package says only "US Govt". The [service](https://www.nlm.nih.gov/vsac/support/usingvsac/vsacfhirapi.html) they come from needs an account, whose [agreement](https://www.nlm.nih.gov/research/umls/knowledge_sources/metathesaurus/release/license_agreement.html) restricts passing on parts | Only to compare |
| HL7's own copy of the CDC's codes (package `hl7.terminology.r4`) | `CC0-1.0` | [In the repository](../../backend/src/main/resources/terminology/README.md), unchanged, with checksums |

`UsCoreCodeLists` puts the lists together from HL7's copy. **They have exactly the same codes as the Library's**, eight
lists for 6.1.0 and five for 9.0.0. A test compares each one with a checksum that was made from the Library's file.

| Way | Why not |
|---|---|
| Copy the Library's files | The licence is not clear |
| Ignore the errors about these codes | A wrong code would then keep the claim |
| Ask a terminology server | It would learn the race of our patients, and a message would have to wait for it |

A right code now passes and a wrong one costs the claim, in both versions. This includes the birth sex, which CareBridge
does not write, but other systems do. The lists are part of the US Core check only, so a wrong code [never stops a
message](0027-claim-us-core-only-after-checking-it.md).

**The cost.** On a laptop, the start takes as long as before, and so does the check of a patient without these fields:
1,000 of them take 5.3 seconds, with and without the lists. With both extensions they take 7.5.

## Consequences

- **The operator UI does not say that it hides something.** Whoever needs to know what is stored has to ask the FHIR
  server.
- **A detail can be lost.** If another system has written "Chinese" and a message then says "Asian", only "Asian" is
  left. It is the same with a more precise value from an older message.
- **A message can remove what another system wrote**, with `""`, as for the name and the gender.
- After a merge, each record keeps its own. Those of the retired one stay on the retired record.
- The codes in old messages, such as `C` for Caucasian, are not in table 0005 of v2.5.1. They count as unknown, so only
  their text is kept.
- If the CDC adds codes, CareBridge does not know them until somebody replaces the two files, and the check refuses
  them. The two files are from 2022, but the Library's lists of 2025 have the same codes.
- **What the check does not see:** a coding without a code system or without a code, about which the validator only
  warns or says nothing. And a coding of another system that names a version of the CDC's list costs the claim although
  the code is right, because the validator looks for exactly that version. CareBridge writes none of these.
- HL7's copy has another spelling than the Library's for four of the detailed races, such as "Israeli" instead of
  "Israeili". That only changes the text if the sender gives none.
