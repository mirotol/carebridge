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

The operator UI came with M4. `frontend/package.json` fixes the exact version of everything it uses. The main parts are:

| Component | Version | Used for |
|---|---|---|
| Node | 24.15 or a later 24 | Building and testing only. [Supported until April 2028](https://github.com/nodejs/Release) |
| React | 19.3.1 | Screens |
| React Router | 8.5.5 | Addresses of the screens |
| TanStack Query | 5.108.9 | Loading and refreshing data |
| TypeScript | 7.1.2 | Checking types |
| Vite | 8.4.4 | Building, and serving the UI during development |
| Vitest | 5.1.2 | Component tests |
| Playwright | 1.66.1 | The browser test |

## Compatibility

HAPI 9.0 is built against Spring Boot 4.0, not 4.2. CareBridge uses only HAPI's client and model libraries, so the
overlap is small. The integration tests run this pairing against a real server, so an incompatible upgrade fails
there. If it ever does, Spring Boot 4.1 is the first fallback.

The integration tests read image versions from `infra/compose.yaml`, so there is one place to change them.
