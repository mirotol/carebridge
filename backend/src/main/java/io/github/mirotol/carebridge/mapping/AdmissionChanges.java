package io.github.mirotol.carebridge.mapping;

import org.hl7.fhir.r4.model.DateType;
import org.hl7.fhir.r4.model.Enumerations.AdministrativeGender;
import org.hl7.fhir.r4.model.HumanName;
import org.hl7.fhir.r4.model.Patient;

import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.hl7.FieldValue;

/**
 * What a message of the admission system changes, in FHIR terms. It is applied to a resource, not turned into
 * one, because the patient may already exist: fields that the message does not mention must keep their values.
 * Applying it to an empty resource gives the mapping for a new one.
 *
 * @param visit null if the message is about the patient only
 */
public record AdmissionChanges(
        AssignedIdentifier medicalRecordNumber,
        FieldValue<HumanName> name,
        FieldValue<String> birthDate,
        FieldValue<AdministrativeGender> gender,
        VisitChanges visit) {

    /** Whether somebody found by medical record number has a birth date that this patient cannot have. */
    public boolean contradictsBirthDateOf(Patient existing) {
        return BirthDates.contradict(birthDate, existing);
    }

    /** The same for the patient with another record number, because a merge has retired this one. */
    public AdmissionChanges withMedicalRecordNumber(AssignedIdentifier surviving) {
        return new AdmissionChanges(surviving, name, birthDate, gender, visit);
    }

    public void applyTo(Patient patient) {
        if (patient.getIdentifier().stream().noneMatch(known -> Identifiers.isSame(known, medicalRecordNumber))) {
            patient.addIdentifier(Identifiers.toIdentifier(medicalRecordNumber, "MR", "Medical record number"));
        }
        if (!(name instanceof FieldValue.Absent)) {
            // Other names, such as a maiden name, are separate facts that PID-5 did not mention.
            patient.getName().removeIf(existing -> !existing.hasUse() || existing.getUse() == HumanName.NameUse.OFFICIAL);
        }
        if (name instanceof FieldValue.Present<HumanName>(var newName)) {
            patient.addName(newName.copy());
        }
        switch (birthDate) {
            case FieldValue.Absent<String>() -> { }
            case FieldValue.Deleted<String>() -> patient.setBirthDateElement(null);
            case FieldValue.Present<String>(var date) -> {
                String known = patient.getBirthDateElement().getValueAsString();
                // 1970 must not replace 1970-05-17.
                if (known == null || !known.startsWith(date)) {
                    patient.setBirthDateElement(new DateType(date));
                }
            }
        }
        switch (gender) {
            case FieldValue.Absent<AdministrativeGender>() -> { }
            case FieldValue.Deleted<AdministrativeGender>() -> patient.setGenderElement(null);
            case FieldValue.Present<AdministrativeGender>(var code) -> patient.setGender(code);
        }
    }
}
