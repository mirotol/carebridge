package io.github.mirotol.carebridge.fhir;

import java.util.List;

/**
 * The parts of a Patient that a search result shows. Every field except {@code resourceId} may be
 * missing, because base FHIR R4 does not require any of them.
 *
 * @param resourceId           the FHIR server's own ID, not a medical record number
 * @param birthDate            kept as text because FHIR allows partial dates such as "1970" or "1970-05"
 * @param medicalRecordNumbers one for each organization that has assigned one
 */
public record PatientSummary(
        String resourceId,
        String name,
        String birthDate,
        String gender,
        List<PatientIdentifier> medicalRecordNumbers) {

    public PatientSummary {
        medicalRecordNumbers = List.copyOf(medicalRecordNumbers);
    }
}
