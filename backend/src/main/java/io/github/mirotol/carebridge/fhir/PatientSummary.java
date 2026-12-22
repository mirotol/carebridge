package io.github.mirotol.carebridge.fhir;

import java.util.List;

/**
 * The parts of a Patient that CareBridge shows. Every field except {@code resourceId} may be
 * missing, because base FHIR R4 does not require any of them.
 *
 * @param resourceId           the FHIR server's own ID, not a medical record number
 * @param birthDate            kept as text because FHIR allows partial dates such as "1970" or "1970-05"
 * @param medicalRecordNumbers one for each organization that has assigned one
 * @param retiredRecordNumbers record numbers that are no longer valid, for example since a merge
 * @param replaced             whether FHIR says that this record must no longer be used, because another one of the same
 *                             person has replaced it. A patient who is only not active has not been replaced
 * @param replacedBy           the server's IDs of the patients that this record names as its replacement. They may have
 *                             been replaced too, or not exist. Empty if the record names none on this server
 */
public record PatientSummary(
        String resourceId,
        String name,
        String birthDate,
        String gender,
        List<PatientIdentifier> medicalRecordNumbers,
        List<PatientIdentifier> retiredRecordNumbers,
        boolean replaced,
        List<String> replacedBy) {

    public PatientSummary {
        medicalRecordNumbers = List.copyOf(medicalRecordNumbers);
        retiredRecordNumbers = List.copyOf(retiredRecordNumbers);
        replacedBy = List.copyOf(replacedBy);
    }
}
