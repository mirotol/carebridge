package io.github.mirotol.carebridge.mapping;

import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.DateType;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Enumerations.AdministrativeGender;
import org.hl7.fhir.r4.model.HumanName;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;

import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.hl7.FieldValue;

/**
 * What an admission changes, in FHIR terms. It is applied to a resource, not turned into one, because
 * the patient may already exist: fields that the message does not mention must keep their values.
 * Applying it to an empty resource gives the mapping for a new one.
 */
public record AdmissionChanges(
        AssignedIdentifier medicalRecordNumber,
        FieldValue<HumanName> name,
        FieldValue<String> birthDate,
        FieldValue<AdministrativeGender> gender,
        AssignedIdentifier visitNumber,
        PatientClass patientClass,
        FieldValue<Coding> admissionType,
        FieldValue<String> admittedAt) {

    private static final String IDENTIFIER_TYPE = "http://terminology.hl7.org/CodeSystem/v2-0203";

    /**
     * Whether somebody found by medical record number has a birth date that this patient cannot have.
     * Partial dates agree if one is the start of the other: 1970 does not contradict 1970-05-17.
     */
    public boolean contradictsBirthDateOf(Patient existing) {
        String known = existing.getBirthDateElement().getValueAsString();
        return known != null
                && birthDate instanceof FieldValue.Present<String>(var date)
                && !known.startsWith(date)
                && !date.startsWith(known);
    }

    public void applyTo(Patient patient) {
        if (patient.getIdentifier().stream().noneMatch(existing -> isSame(existing, medicalRecordNumber))) {
            patient.addIdentifier(identifier(medicalRecordNumber, "MR", "Medical record number"));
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

    public void applyTo(Encounter encounter, Reference patient) {
        if (encounter.getIdentifier().stream().noneMatch(existing -> isSame(existing, visitNumber))) {
            encounter.addIdentifier(identifier(visitNumber, "VN", "Visit number"));
        }
        encounter.setSubject(patient);
        encounter.setClass_(patientClass.encounterClass().copy());
        encounter.setStatus(patientClass.status());
        switch (admissionType) {
            case FieldValue.Absent<Coding>() -> { }
            case FieldValue.Deleted<Coding>() -> encounter.setType(null);
            case FieldValue.Present<Coding>(var coding) -> {
                encounter.setType(null);
                encounter.addType(new CodeableConcept(coding.copy()));
            }
        }
        switch (admittedAt) {
            case FieldValue.Absent<String>() -> { }
            case FieldValue.Deleted<String>() -> encounter.getPeriod().setStartElement(null);
            case FieldValue.Present<String>(var time) -> encounter.getPeriod().setStartElement(new DateTimeType(time));
        }
    }

    private static boolean isSame(Identifier existing, AssignedIdentifier wanted) {
        return wanted.system().equals(existing.getSystem()) && wanted.value().equals(existing.getValue());
    }

    private static Identifier identifier(AssignedIdentifier assigned, String typeCode, String typeText) {
        var identifier = new Identifier().setSystem(assigned.system()).setValue(assigned.value());
        identifier.getType().setText(typeText).addCoding().setSystem(IDENTIFIER_TYPE).setCode(typeCode);
        return identifier;
    }
}
