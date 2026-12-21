# 13. Show patient data only when somebody asks

Accepted, December 2026

## Context

Somebody who investigates a failed message often needs to see what the hospital sent and whom it is about. Both are
patient data. [ADR 4](0004-store-messages-before-processing.md) kept payloads out of every API response, which was safe
but left the operator with a database client.

Most of the work needs no patient data: the status, the faulty field and the reason are enough.

## Decision

- **The list and the details of a message stay free of patient data.** The problems name fields and never quote them.
- **The original message has its own endpoint.** The UI calls it only when the operator chooses "Show original".
- **Lab results are shown only on the page of the patient**, together with the visits. The list of messages says that a
  message has lab results, but not which.
- **The patient is looked up on request**, by the record number that CareBridge
  [stores for the order of messages](0011-keep-messages-for-one-patient-in-order.md). The operator sees the patient as
  they are on the FHIR server now. Storing the FHIR ID with each message would be more direct, but it would be one more
  link to a person, and it could be out of date.
- **No copies stay behind.** These answers carry
  [`Cache-Control: no-store`](https://www.rfc-editor.org/rfc/rfc9111.html#section-5.2.2.5). The UI drops the data as soon
  as it leaves the screen, instead of after the five minutes that its query library would
  [keep it by default](https://tanstack.com/query/v5/docs/framework/react/reference/useQuery). Names and record numbers
  are not in the addresses of the screens, in page titles or in browser storage, because the browser history would keep
  them.

## Consequences

- **This alone is not access control.** Since [ADR 20](0020-log-in-with-a-session-and-two-roles.md), the endpoints with
  patient data are for supervisors only, and an operator does not see the buttons that lead to it. Whoever can log in
  as a supervisor can still read every patient. Since [ADR 22](0022-keep-an-append-only-audit-trail.md), the audit
  trail records who looked at what.
- The search for a patient sends the name or record number as part of an API address. CareBridge does not log it, but a
  proxy in front of it might.
- The FHIR server logged it too: the HAPI image writes the parameters of every search in the address to its log. Since
  [ADR 22](0022-keep-an-append-only-audit-trail.md), CareBridge sends searches for a name or a record number in the
  body of a batch, which the log leaves out. The FHIR server still stores each search in its own database.
- The address of a patient's screen contains the FHIR server's ID for that person, and it stays in the browser history.
- Some messages have no stored record number, so their patient cannot be looked up: those rejected while they were read,
  those that repeat a control ID, and those from before CareBridge stored the number (migration `V7`).
- Several patients can share a record number. The UI then shows all of them and says that something is wrong.
- After a reload the operator has to search again.
