package io.github.mirotol.carebridge.fhir;

import java.time.Instant;

/**
 * Whether the FHIR server works, as far as the last check has shown.
 *
 * @param reachable null until the first check has ended
 * @param since     the first check with this answer, by CareBridge's own clock, or null as long as reachable is
 */
public record FhirServerState(Boolean reachable, Instant since) {

    static final FhirServerState UNKNOWN = new FhirServerState(null, null);

    FhirServerState after(boolean answered, Instant checkedAt) {
        return Boolean.valueOf(answered).equals(reachable) ? this : new FhirServerState(answered, checkedAt);
    }
}
