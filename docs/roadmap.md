# Roadmap

**M1 to M4 form the first usable version:** an admission message becomes a linked Patient and Encounter, survives
failures without creating duplicates, and can be inspected in a small UI.

| Milestone | Done when | Status |
|---|---|---|
| **M1 FHIR foundation** | One command starts and seeds the stack; a Java client searches patients | Done |
| **M2 Admissions** | An ADT^A01 message sent over HTTP is stored, mapped, validated and written in one transaction; bad input is rejected with a useful explanation | In progress |
| **M3 Reliability** | Tests prove recovery from duplicates, outages and a timeout after a write | Planned |
| **M4 Operator UI** | Message list and detail, controlled retry, patient view | Planned |
| **M5 Lab results** | ORU^R01 messages become linked reports and observations, including corrections | Planned |
| **M6 MLLP and updates** | An interface engine sends messages over MLLP; A08 updates respect event order | Planned |
| **M7 Secured demo** | Login, audit trail and a guided demo | Planned |

## Open design questions

- **M2:** Which time zone applies when a source's timestamps have none? What happens to existing fields when a
  sparse message updates a patient?
- **M3:** If a message fails, do later messages for the same patient wait?
- **M6:** How is an update that arrives late recognized?

## Out of scope for now

Native FHIR intake, pharmacy messages, US Core validation, public hosting, a message broker, an external identity
provider and cloud deployment.
