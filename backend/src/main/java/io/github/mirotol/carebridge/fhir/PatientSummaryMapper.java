package io.github.mirotol.carebridge.fhir;

import java.util.List;

import org.hl7.fhir.r4.model.HumanName;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Patient;

final class PatientSummaryMapper {

    private static final String IDENTIFIER_TYPE = "http://terminology.hl7.org/CodeSystem/v2-0203";
    private static final String MEDICAL_RECORD_NUMBER = "MR";

    private PatientSummaryMapper() {
    }

    static PatientSummary toSummary(Patient patient) {
        return new PatientSummary(
                patient.getIdElement().getIdPart(),
                displayName(patient),
                patient.getBirthDateElement().getValueAsString(),
                patient.hasGender() ? patient.getGender().toCode() : null,
                medicalRecordNumbers(patient));
    }

    /** Prefers the official name, since a patient can also have maiden names, nicknames and old names. */
    private static String displayName(Patient patient) {
        return patient.getName().stream()
                .filter(name -> name.getUse() == HumanName.NameUse.OFFICIAL)
                .findFirst()
                .or(() -> patient.getName().stream().findFirst())
                .map(name -> name.hasText() ? name.getText() : name.getNameAsSingleString())
                .orElse(null);
    }

    /** Patients also carry SSNs, passports and licenses, so only identifiers typed "MR" are included. */
    private static List<PatientIdentifier> medicalRecordNumbers(Patient patient) {
        return patient.getIdentifier().stream()
                .filter(identifier -> identifier.getType().hasCoding(IDENTIFIER_TYPE, MEDICAL_RECORD_NUMBER))
                .filter(Identifier::hasSystem)
                .filter(Identifier::hasValue)
                .map(identifier -> new PatientIdentifier(identifier.getSystem(), identifier.getValue()))
                .toList();
    }
}
