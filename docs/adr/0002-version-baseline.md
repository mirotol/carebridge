# 2. Version baseline

Accepted, December 2026

## Decision

| Component | Version | Reason |
|---|---|---|
| Java | 21 | Long-term support release |
| Spring Boot | 4.2.1 | Open-source support for 4.0 ends on 31 December 2026 |
| HAPI FHIR client | 9.0.1 | Uses Jackson 3, as Spring Boot 4 does |
| HAPI server image | v9.0.0-1 | Newest published image; supports amd64 and arm64 |
| PostgreSQL | 16.16 | The major version in HAPI's own Compose file |
| FHIR | R4 (4.0.1) | The version US Core is built on |

Spring Boot manages the versions of JUnit, AssertJ and Testcontainers.

## Compatibility

HAPI 9.0 is built against Spring Boot 4.0, not 4.2. CareBridge uses only HAPI's client and model libraries, so the
overlap is small. The integration tests run this pairing against a real server, so an incompatible upgrade fails
there. If it ever does, Spring Boot 4.1 is the first fallback.

The integration tests read image versions from `infra/compose.yaml`, so there is one place to change them.
