# Codes for race and ethnicity

The [race and ethnicity codes](https://terminology.hl7.org/5.0.0/CodeSystem-CDCREC.html) of the US Centers for Disease
Control and Prevention (CDC), as HL7 International publishes them. CareBridge uses them to translate PID-10 and PID-22,
and to check the US Core extensions. [ADR
30](../../../../../docs/adr/0030-store-race-and-ethnicity-without-showing-them.md) says why.

| File | Has |
|---|---|
| `CodeSystem-v3-Race.json` | 921 races: 6 categories, and their details inside them |
| `CodeSystem-v3-Ethnicity.json` | 43 ethnicities: 2 categories, and the details of one of them |

- **Source.** The folder `package` in <https://packages.fhir.org/hl7.terminology.r4/5.0.0>, the version that US Core
  6.1.0 names. Downloaded on 22 December 2026. The SHA-1 checksum of the package was the same as in the [registry's
  list](https://packages.fhir.org/hl7.terminology.r4): `44cb0600d9483d3a2411a02739edcfdbce8e92c1`.
- **Unchanged.** `SHA256SUMS` has the checksum of each file, and `RaceAndEthnicityCodesTest` compares it.
- **Licence.** `CC0-1.0`, according to `package/package.json`. The CDC's codes themselves are [in the public
  domain](https://terminology.hl7.org/5.0.0/CodeSystem-CDCREC.html).

HL7 has given these two code systems addresses of their own (`v3-Race`, `v3-Ethnicity`) and has replaced them by the
CDC's, `urn:oid:2.16.840.1.113883.6.238`. That one has the same codes, but HL7 publishes it without them. CareBridge
takes the codes from here and always writes the CDC's address, which US Core demands.

To check the files by hand, run this in this folder:

```bash
shasum -a 256 -c SHA256SUMS
```

## Compared with the official lists

US Core refers to lists of the US National Library of Medicine. `UsCoreCodeLists` makes them from the files above, and
`UsCoreCodeListsTest` compares each one with a checksum of the official list. These come from two packages, which are
not in the repository:

| Package | For | SHA-1 of the package |
|---|---|---|
| [`us.nlm.vsac` 0.11.0](https://packages.simplifier.net/us.nlm.vsac/0.11.0) | US Core 6.1.0, which names this version | `4981b0c2f43b1ad8d8ce54257bb7094038de1950` |
| [`us.nlm.vsac` 0.24.0](https://packages-cdn.fhir.org/web/us.nlm.vsac-0.24.0.tgz) | US Core 9.0.0, which names none. It was the newest in the [registry](https://packages2.fhir.org/packages/us.nlm.vsac) | `cfdd5f60f6098be1f8ce1d267a621e9846f96f44` |

Each checksum is the SHA-256 of all codes in `expansion.contains` of the list, written as `system|code`, sorted, and
with a line feed between them.
