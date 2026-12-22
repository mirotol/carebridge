package io.github.mirotol.carebridge.mapping;

import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.MISSING_VALUE;

import java.util.ArrayList;
import java.util.List;

import org.hl7.fhir.r4.model.Base;
import org.hl7.fhir.r4.model.DateType;
import org.hl7.fhir.r4.model.Enumerations.AdministrativeGender;
import org.hl7.fhir.r4.model.HumanName;
import org.hl7.fhir.r4.model.Patient;

import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.hl7.FieldValue;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/**
 * What a message of the admission system changes, in FHIR terms. It is applied to a resource, not turned into
 * one, because the patient may already exist: fields that the message does not mention must keep their values.
 * Applying it to an empty resource gives the mapping for a new one.
 *
 * @param genderNotUnderstood whether the message has a gender that we do not know. There is a warning about it already
 * @param visit               null if the message is about the patient only
 */
public record AdmissionChanges(
        AssignedIdentifier medicalRecordNumber,
        FieldValue<HumanName> name,
        FieldValue<String> birthDate,
        FieldValue<AdministrativeGender> gender,
        boolean genderNotUnderstood,
        ContactChanges contactDetails,
        RaceAndEthnicityChanges raceAndEthnicity,
        VisitChanges visit) {

    private static final MessageIssue NO_NAME = MessageIssue.warning(MISSING_VALUE, "PID-5",
            "No name is known for the patient, because this message has none or removes it. The patient was written "
                    + "with a name that is marked as unknown");
    private static final MessageIssue NO_GENDER = MessageIssue.warning(MISSING_VALUE, "PID-8",
            "No gender is known for the patient, because this message has none or removes it. The patient was written "
                    + "with the gender \"unknown\"");

    /** Whether somebody found by medical record number has a birth date that this patient cannot have. */
    public boolean contradictsBirthDateOf(Patient existing) {
        return BirthDates.contradict(birthDate, existing);
    }

    /** The same for the patient with another record number, because a merge has retired this one. */
    public AdmissionChanges withMedicalRecordNumber(AssignedIdentifier surviving) {
        return new AdmissionChanges(
                surviving, name, birthDate, gender, genderNotUnderstood, contactDetails, raceAndEthnicity, visit);
    }

    /**
     * Returns what somebody should know. If the message changes anything, what is still missing is then marked as
     * unknown. If not, the patient stays as they are, so that a repeated message never makes a new version.
     */
    public List<MessageIssue> applyTo(Patient patient) {
        Patient before = patient.copy();
        applyFields(patient);
        if (patient.equalsDeep(before)) {
            return List.of();
        }
        boolean nameMissing = !patient.hasName();
        boolean genderMissing = !patient.hasGender();
        MissingValues.fillIn(patient);
        // Only when it becomes unknown, not again with every message until somebody sends it.
        var issues = new ArrayList<MessageIssue>();
        if (nameMissing && !Base.compareDeep(before.getName(), patient.getName(), true)) {
            issues.add(NO_NAME);
        }
        if (genderMissing && !genderNotUnderstood && before.getGender() != patient.getGender()) {
            issues.add(NO_GENDER);
        }
        return issues;
    }

    private void applyFields(Patient patient) {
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
        contactDetails.applyTo(patient);
        raceAndEthnicity.applyTo(patient);
    }
}
