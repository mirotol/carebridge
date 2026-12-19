# 6. Change only what the message states

Accepted, December 2026

## Context

An admission message describes part of a patient. The FHIR server may know more, such as a phone number or a maiden
name from another system. A FHIR update replaces the whole resource, so sending only what the message contains would
erase the rest without any error.

HL7 v2 also has two kinds of empty. `||` says nothing about a field, while `|""|` says that the value was removed.

## Decision

- The mapping produces changes, not finished resources. They are applied to the resource that the server already has,
  or to an empty one for a new patient. Both cases use the same code.
- A field that is left out keeps its value, a removed one is cleared, and a given one is replaced. The Java type
  `FieldValue` has one case for each, and a `switch` that forgets one does not compile.
- An unknown code in an optional field changes nothing and adds a warning. An admission should not wait because of an
  odd admission type. Where FHIR requires the value, as for the patient class, an unknown code rejects the message.

## Consequences

- Every update needs a read first, and somebody else can change the patient in between.
  [ADR 8](0008-write-admissions-safely.md) deals with this.
- The last sender to state a value wins. CareBridge does not yet know whether one source is more reliable than another.
- Warnings are only useful if somebody looks at them. The operator UI marks these messages and can list them, but it
  alerts nobody.
