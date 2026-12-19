# CareBridge

See [README.md](README.md) for what it does and how to run and test it, and [docs/adr](docs/adr) for decisions
already made.

## Check official documentation

Do not rely on memory for an API, option, default, code or spec rule that this repository does not already show.
Look it up before writing code or stating it as fact.

1. Start with this repository: the decision records, [the admission mapping](docs/mappings) and the tests.
2. Find the version in use in `backend/build.gradle.kts` or `infra/compose.yaml`.
3. Read the official source below for that version.
4. Link the page you used. If you could not confirm something, say so instead of guessing.

| Topic | Official source |
|---|---|
| FHIR | https://hl7.org/fhir/R4/. Always R4: unversioned `hl7.org/fhir/` links show a newer release |
| HL7 v2 messages | v2.5.1, hosted by HL7 Europe: https://www.hl7.eu/HL7v2x/v251/std251/hl7.html |
| HL7 v2 to FHIR mapping | https://hl7.org/fhir/uv/v2mappings/ |
| Code systems | https://terminology.hl7.org/ |
| HAPI FHIR client and validator | https://hapifhir.io/hapi-fhir/docs/ |
| HAPI HL7 v2 parser | https://hapifhir.github.io/hapi-hl7v2/ |
| Spring Boot | https://docs.spring.io/spring-boot/4.2/reference/ |
| PostgreSQL | https://www.postgresql.org/docs/16/ |

Context7 is a quick way to search the library docs, but it may serve another version. Read its version note. If the
version differs and the detail matters, confirm it on the official page, in the library's source or with a test.

For healthcare standards:

- Say where a rule comes from: base FHIR, a profile such as US Core, the v2-to-FHIR guide, or our own choice.
  A field that US Core requires may be optional in base FHIR.
- Never guess a code or a code system URL. Look it up.
- Passing our validator does not prove that a resource conforms to a profile such as US Core.
