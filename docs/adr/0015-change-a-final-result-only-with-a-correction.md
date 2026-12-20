# 15. Change a final lab result only with a correction

Accepted, December 2026

## Context

A laboratory sends a result, and somebody treats the patient because of it. Hours later, the laboratory finds that the
value was wrong. The record then has to show the right value, and also that there was a wrong one. Otherwise nobody can
understand the treatment, or notice that it has to change.

To correct a result, CareBridge first has to find it. HL7 v2.5.1 has no field with an identifier for a single result.

## Decision

**A result is identified by its order number, its test and its sub-ID.** The order number alone is not enough, because
an order usually has several tests. The test is needed too, but one test can occur several times in an order, for
example when a culture finds two kinds of bacteria. Then only the sub-ID tells the results apart. CareBridge makes
[an identifier from the three parts](../mappings/oru-r01.md#identifiers). The position in the message would be simpler,
but a correction often has only the result that it corrects.

**Only a correction may change a final result.** HL7 v2.5.1 says the same of the status `F`: "Can only be changed with a
corrected result". A message that brings another value without calling it a correction is rejected. It may be a
correction that somebody forgot to mark, or an old message that comes late, and
[CareBridge does not guess](0005-reject-rather-than-guess.md). A corrected result says that it was corrected, and the
FHIR server keeps the old version in its history.

**A withdrawn result stays visible, with its value.** If it were deleted, a person who has seen it would look for it in
vain, and would not learn that it was wrong. It becomes `entered-in-error`, and the operator UI strikes the value
through and says "do not use" in words.

[The mapping document](../mappings/oru-r01.md#corrections) has the rules for every status.

## Consequences

- A laboratory that changes the code or the sub-ID of a test creates a second result instead of correcting the first.
  The wrong one then stays final.
- A laboratory that does not mark its corrections gets rejections, and its results are missing until it does.
- The operator UI shows that a result was corrected, but not what it was before. For that, somebody has to ask the FHIR
  server.
- Some ways of changing a result leave no trace in its status. They are among the
  [known limits](../mappings/oru-r01.md#known-limits).
