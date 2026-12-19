# 4. Store every message before processing it

Accepted, December 2026

## Context

A hospital system treats a message as delivered once we accept it, and may not send it again. If CareBridge then
fails while reading it, the admission is lost. Failures also need the original message to be diagnosed or replayed.

## Decision

- Save the message before parsing it, and answer only after the save has succeeded. If it cannot be saved, the
  sender gets an error and knows to try again.
- Store the exact bytes, not text. HL7 v2 messages name their own character set, so decoding too early can damage
  names. The original also has to stay unchanged as evidence.
- Keep message data in CareBridge's own PostgreSQL database, in a separate container from the FHIR server's.
- Use Flyway for the schema and Spring's `JdbcClient` for access, rather than JPA. There are few tables, and the
  retry queue planned for M3 depends on precise SQL such as row locking.

## Consequences

- Accepting a message and processing it are separate facts. The API reports them separately: `202 Accepted` with
  status `RECEIVED` promises storage and nothing more.
- Malformed messages are stored too, so that someone can see what was sent.
- The database holds full message content. Logs leave it out, and so did every API response until the operator UI
  needed it. [ADR 13](0013-show-patient-data-only-on-request.md) adds one endpoint that returns it on request. Retention
  and access control are needed before this could run anywhere shared.
