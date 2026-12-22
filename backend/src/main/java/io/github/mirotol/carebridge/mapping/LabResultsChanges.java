package io.github.mirotol.carebridge.mapping;

import java.util.List;

import org.hl7.fhir.r4.model.Patient;

import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.hl7.FieldValue;

/**
 * What a message with lab results changes, in FHIR terms. The patient and the visit are only looked up:
 * a laboratory reports results and does not decide who the patient is.
 *
 * @param visitNumber null if the message has none that can be used
 */
public record LabResultsChanges(
        AssignedIdentifier medicalRecordNumber,
        FieldValue<String> birthDate,
        AssignedIdentifier visitNumber,
        List<ReportChanges> reports) {

    public LabResultsChanges {
        reports = List.copyOf(reports);
    }

    /** Whether somebody found by medical record number has a birth date that this patient cannot have. */
    public boolean contradictsBirthDateOf(Patient existing) {
        return BirthDates.contradict(birthDate, existing);
    }

    /** The same for the patient with another record number, because a merge has retired this one. */
    public LabResultsChanges withMedicalRecordNumber(AssignedIdentifier surviving) {
        return new LabResultsChanges(surviving, birthDate, visitNumber, reports);
    }
}
