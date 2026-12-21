# Roadmap

**M1 to M4 form the first usable version:** an admission message becomes a linked Patient and Encounter, survives
failures without creating duplicates, and can be inspected in a small UI.

| Milestone | Done when | Status |
|---|---|---|
| **M1 FHIR foundation** | One command starts and seeds the stack; a Java client searches patients | Done |
| **M2 Admissions** | An ADT^A01 message sent over HTTP is stored, mapped, validated and written in one transaction; bad input is rejected with a useful explanation | Done |
| **M3 Reliability** | Tests prove recovery from duplicates, outages and a timeout after a write | Done |
| **M4 Operator UI** | Message list and detail, retry button, patient view | Done |
| **M5 Lab results** | ORU^R01 messages become linked reports and observations, including corrections, and can be seen in the patient view | Done |
| **M6 MLLP and updates** | An interface engine sends messages over MLLP; A08 updates respect event order | Planned |
| **M7 Secured demo** | Login, audit trail and a guided demo | Planned |

## Left out of M4

Ideas for the operator UI that the first version does not need. None of them has a milestone yet:

- An overview with numbers, such as how many messages failed today.
- A page for each connected system, with its settings and when it last sent something.
- A validator: paste a message and see what CareBridge would make of it, without storing it.
- The raw FHIR JSON of a patient or visit.
- Conditions in the patient view. The synthetic dataset already has them.

## Left out of M5

The [mapping document](mappings/oru-r01.md#what-is-ignored) says what happens to these today. None of them has a
milestone yet:

- Comments on results (NTE). They can change how a result should be read, so CareBridge warns about them.
- Documents and images, such as a report as a PDF.
- Microbiology: tests that belong to the result of another test, such as resistance after a culture.
- Specimens.
- The doctors who ordered the test or are responsible for the result.
- Earlier values of a corrected result in the operator UI. The FHIR server has them.

## Open design questions

- **M6, answered:** How is an update that arrives late recognized? By [the time when it was
  recorded](adr/0018-judge-age-by-the-recorded-time.md). Can the visit in an overtaken message still be used? Yes,
  without the patient's outdated data.
- **M7:** An update that corrects a birth date is rejected, because it could be about somebody else. Who may approve it?
- **M7:** Wrong credentials count as a permanent failure. What should happen to messages when a login expires?
- **M7:** Who may see original messages? Today it is everybody who can open the UI.
- **M7:** Who pressed retry? CareBridge records every attempt, but not who started it.
- **M7:** The FHIR server [logs the names and record numbers](adr/0013-show-patient-data-only-on-request.md) that
  CareBridge searches for. How can they be kept out of that log?

## Out of scope for now

Native FHIR intake, pharmacy messages, US Core validation, public hosting, a message broker, an external identity
provider and cloud deployment.
