package io.github.mirotol.carebridge.fhir;

import java.util.List;

/**
 * One patient, where to reach them, and their latest visits. The addresses and contacts are only here and not in
 * {@link PatientSummary}, because nobody needs them to find a patient.
 *
 * @param visits        newest first, with visits that have no start time last
 * @param hasMoreVisits whether the patient has older visits that are not included
 */
public record PatientDetails(
        PatientSummary patient,
        List<PatientAddress> addresses,
        List<PatientContact> contacts,
        List<Visit> visits,
        boolean hasMoreVisits) {

    public PatientDetails {
        addresses = List.copyOf(addresses);
        contacts = List.copyOf(contacts);
        visits = List.copyOf(visits);
    }
}
