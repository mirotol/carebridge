# 14. Page messages with a cursor, and cap patient results

Accepted, December 2026

## Context

The message list grows without end, and new messages arrive at the top while somebody reads it. With page numbers, every
new message moves the others down, so page 2 repeats the end of page 1.

Patients come from the FHIR server, which has its own rules. It need not say how many matches there are:
[`Bundle.total` is optional](https://hl7.org/fhir/R4/search.html#total) in base FHIR.

## Decision

**A page of messages ends with a cursor.** It names the last message on the page by its arrival time and ID, and the
next page starts right after it. The ID decides between messages that arrived at the same moment. PostgreSQL can
[compare both at once](https://www.postgresql.org/docs/16/functions-comparisons.html#ROW-WISE-COMPARISON) and finds the
place with an index, however far down it is.

**Patient results stop at 50**, with `hasMore` if others match too. CareBridge asks for 51 to find out. The UI then asks
the operator to refine the search. A patient's visits are limited in the same way, newest first. Somebody who looks for
one person is better served by a more exact search than by page 7, and a total would be a number that the server may not
give.

## Consequences

- Nobody can jump to a certain page of messages or see how many there are.
- The filters have no index of their own. If very few messages match, PostgreSQL has to read many others to fill a page.
- The 50 patients are in no particular order. If a common name matches more, the one who is needed may be missing. Then
  only a longer part of the name or the record number helps.
- Visits older than the newest 50 cannot be seen in CareBridge at all.
- The format of the cursor is not part of the API. Callers may only pass on what they were given.
