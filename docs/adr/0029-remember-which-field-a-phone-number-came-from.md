# 29. Remember which field an address or a phone number came from

Accepted, December 2026

## Context

CareBridge now keeps the address (PID-11), the home phone (PID-13) and the business phone (PID-14) of a patient. The
rule is [the same as for the name](0006-change-only-what-the-message-states.md): a field that says nothing changes
nothing, `""` removes, and a new value replaces what the field said before.

For the name this is easy: PID-5 gives the one official name, and FHIR marks it with `use: official`. Here it is not.
All three fields can hold several values, PID-13 and PID-14 end up in the same list, `Patient.telecom`, and other
systems write to both lists too. If PID-13 is `""`, which entries go?

`use` cannot tell. A mobile number is `use: mobile`, whether it came from PID-13, from PID-14 or from another system. An
email address may have any use. PID-11 can bring a home, a work and a temporary address, and so can somebody else.

## Decision

**Each entry that CareBridge writes says in an extension which field it came from:**

```json
{
  "extension": [{
    "url": "https://carebridge.example/fhir/StructureDefinition/hl7-v2-field",
    "valueString": "PID-13"
  }],
  "system": "phone",
  "value": "+1 212 5550102",
  "use": "mobile"
}
```

**A field changes only the entries with its own name.** It speaks about all of them at once: what it does not repeat is
gone. PID-13 never touches what PID-14 said, not even if both have the same number, and neither touches an entry
without the extension.

| Way to tell them apart | Why not |
|---|---|
| By `use`: `home` belongs to PID-13 and `work` to PID-14 | Every mobile number would have to be called a home or a work number. For addresses it does not work at all |
| By reading the last message again that had the field | That can be any older one, and it does not say what was written: it could have been outdated or refused |
| By the `id` of the entry | FHIR has it for [references inside a resource](https://hl7.org/fhir/R4/element.html#id), and says nothing about keeping it |
| **By an extension** | This is FHIR's own way to say more. Other systems [should keep extensions that they do not know](https://hl7.org/fhir/R4/extensibility.html#exchange) |

**What another system says already is not repeated.** If it has written the same entry without the extension, CareBridge
adds none. Otherwise a system that drops extensions would cause one more copy after every message.

**What cannot be used never removes what is known.** If a field has values but none that CareBridge can use, it counts
as empty, with a warning. If it can use some of them, those replace the old ones, and the warning says that something was
left out.

**None of the fields can stop a message, or cost the patient the
[claim of US Core](0027-claim-us-core-only-after-checking-it.md).** US Core asks for none of them, so nothing is written
if they are missing, [no placeholder](0028-say-that-a-value-is-missing.md) and no warning. But every entry in `telecom`
[must have a system and a value](https://hl7.org/fhir/us/core/STU6.1/StructureDefinition-us-core-patient.html), so
CareBridge writes only entries that have both. A state is kept as sent. US Core has a list of two-letter codes for it,
but [allows another text](0027-claim-us-core-only-after-checking-it.md#how-it-is-checked) if none of them fits, as for an
address in Canada.

**Only supervisors see them, and only on the patient's page.** The API has them in the answer for one patient. The
search, and the patient of a message, leave them out also for supervisors, because nobody needs them to find a patient.
Operators get [no patient data at all](0020-log-in-with-a-session-and-two-roles.md).

## Consequences

- **For a US address with the state written in full, the profile wants the two-letter code.** CareBridge does not
  translate it and cannot check it, so the claim of US Core does not prove that the state is right.
- If another system drops the extension, CareBridge can no longer take the entry back. A later new number is then added
  next to the old one. That is the safe side: too much is kept, and nothing of somebody else is deleted.
- For the same reason, `""` does not remove a number that another system has written too.
- A system that changes one of our entries [should remove the extension](https://hl7.org/fhir/R4/extensibility.html#exchange),
  because it does not understand it. The entry is then its own, and CareBridge leaves it alone. If it keeps the
  extension, the next message with that field puts its own value back.
- FHIR demands that the address of an extension [leads to its
  definition](https://hl7.org/fhir/R4/extensibility.html#Extension). Ours has none: `carebridge.example` is a reserved
  name that nobody can open, and the definition is only this document. An installation with real partners would need a real address and a `StructureDefinition`.
- The extension names the field but not the sender. If two hospital systems write to the same patient, the last message
  wins, as for the name.
- After a merge, the surviving patient keeps their own address and numbers. Those of the retired one stay on the retired
  record.
