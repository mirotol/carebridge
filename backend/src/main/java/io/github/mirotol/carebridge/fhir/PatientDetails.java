package io.github.mirotol.carebridge.fhir;

import java.util.List;

/**
 * One patient and their latest visits.
 *
 * @param visits        newest first, with visits that have no start time last
 * @param hasMoreVisits whether the patient has older visits that are not included
 */
public record PatientDetails(PatientSummary patient, List<Visit> visits, boolean hasMoreVisits) {

    public PatientDetails {
        visits = List.copyOf(visits);
    }
}
