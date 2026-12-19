# 1. Run HAPI FHIR as a separate server that owns clinical data

Accepted, December 2026

## Context

CareBridge needs somewhere to keep FHIR resources. It could embed HAPI's JPA server, store resources in its own
tables, or call a FHIR server over HTTP.

## Decision

Run the published HAPI JPA server image in its own container with its own database. CareBridge uses only the FHIR
REST API and never reads HAPI's tables. Message history and processing state will live in a CareBridge database.

Only the `fhir` package may use the HAPI client. An ArchUnit test enforces this.

## Consequences

- The integration matches real work, where the FHIR server belongs to an EHR or a vendor. Changing servers should
  mean changing one package.
- One database transaction cannot cover both a FHIR write and our own status update. A write can succeed while its
  response is lost, so retries must be safe to repeat. [ADR 10](0010-retry-from-the-database.md)
  deals with this.
- Developers run one more container, which uses about 1 GB of memory.
