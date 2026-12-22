# US Core packages

The official packages of the [US Core Implementation Guide](https://hl7.org/fhir/us/core/), by HL7 International. They
contain the rules that CareBridge checks its resources against. [ADR 27](../../../../../docs/adr/0027-claim-us-core-only-after-checking-it.md)
says why.

| File | Used for | Downloaded from |
|---|---|---|
| `hl7.fhir.us.core-6.1.0.tgz`, in this folder | Running CareBridge, and the tests | <https://packages.fhir.org/hl7.fhir.us.core/6.1.0> |
| `hl7.fhir.us.core-9.0.0.tgz`, in `src/test/resources/us-core` | The tests only | <https://packages.fhir.org/hl7.fhir.us.core/9.0.0> |

- **Unchanged.** Downloaded on 22 December 2026. The SHA-1 checksums were the same as in the
  [registry's list](https://packages.fhir.org/hl7.fhir.us.core). `SHA256SUMS` in each folder has the SHA-256 checksum,
  and `ResourceValidatorTest` compares it with the file.
- **Licence.** `CC0-1.0`, according to `package/package.json` in each file.

To check a file by hand, run this in its folder:

```bash
shasum -a 256 -c SHA256SUMS
```
