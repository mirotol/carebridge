package io.github.mirotol.carebridge.mapping;

import org.hl7.fhir.r4.model.Patient;

import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.hl7.FieldValue;

/**
 * Which two patients a message merges. Nothing else in it is used: HL7 asks for a separate update (ADT^A08) if other
 * data have changed.
 *
 * @param birthDate only a check, and never written
 */
public record PatientMergeChanges(
        AssignedIdentifier survivingNumber, AssignedIdentifier retiredNumber, FieldValue<String> birthDate) {

    /** Whether somebody found by one of the numbers has a birth date that this patient cannot have. */
    public boolean contradictsBirthDateOf(Patient existing) {
        return BirthDates.contradict(birthDate, existing);
    }

    /** Whether two patients cannot be the same person. The message alone would not show it if it has no date. */
    public static boolean haveOtherBirthDates(Patient one, Patient other) {
        return BirthDates.contradict(FieldValue.of(one.getBirthDateElement().getValueAsString()), other);
    }
}
