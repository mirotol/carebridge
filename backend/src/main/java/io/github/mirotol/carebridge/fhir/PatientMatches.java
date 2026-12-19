package io.github.mirotol.carebridge.fhir;

import java.util.List;

/**
 * The patients that a search found, up to a limit.
 *
 * @param hasMore whether others match too. There is no total, because FHIR lets a server leave it out
 */
public record PatientMatches(List<PatientSummary> patients, boolean hasMore) {

    public PatientMatches {
        patients = List.copyOf(patients);
    }
}
