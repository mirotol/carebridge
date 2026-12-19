# 3. Commit a small synthetic dataset and load it with PUT

Accepted, December 2026

## Context

Demos and tests need the same patients every time. Synthea's output changes with its seed, its dates and the time
zone of the machine. Its bundles also use `POST Patient`, so each load would create new copies.

## Decision

- Commit the generated files. Synthea runs only when someone chooses to change the dataset.
- Fix the Synthea version and checksum, the seeds, the dates and the time zone in `scripts/generate-fixtures.sh`.
- Rewrite every entry from `POST <type>` to `PUT <type>/<id>`. Loading again updates the same resources.
- Export only Patient, Encounter, Observation, DiagnosticReport and Condition, plus the organizations, locations and
  practitioners they refer to.

## Consequences

- The repository carries about 4 MB of JSON.
- Choosing resource IDs ourselves is acceptable for seed data we own. Real source systems do not choose our server's
  IDs, so message processing will match on business identifiers instead.
- Regenerating the data with another seed means updating the patient named in the integration tests.
