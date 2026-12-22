package io.github.mirotol.carebridge.fhir;

import java.util.List;
import java.util.function.Predicate;

import org.hl7.fhir.instance.model.api.IIdType;
import org.hl7.fhir.r4.model.HumanName;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Identifier.IdentifierUse;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Patient.LinkType;
import org.hl7.fhir.r4.model.Patient.PatientLinkComponent;

final class PatientSummaryMapper {

    static final String IDENTIFIER_TYPE = "http://terminology.hl7.org/CodeSystem/v2-0203";
    private static final String MEDICAL_RECORD_NUMBER = "MR";

    private PatientSummaryMapper() {
    }

    static PatientSummary toSummary(Patient patient) {
        List<PatientLinkComponent> replacements = patient.getLink().stream()
                .filter(link -> link.getType() == LinkType.REPLACEDBY)
                .toList();
        return new PatientSummary(
                patient.getIdElement().getIdPart(),
                displayName(patient),
                patient.getBirthDateElement().getValueAsString(),
                patient.getGender() == null ? null : patient.getGender().toCode(),
                medicalRecordNumbers(patient, identifier -> identifier.getUse() != IdentifierUse.OLD),
                medicalRecordNumbers(patient, identifier -> identifier.getUse() == IdentifierUse.OLD),
                !replacements.isEmpty(),
                patientsOnThisServer(replacements, patient));
    }

    /**
     * Prefers the official name, since a patient can also have maiden names, nicknames and old names. Null if there is
     * none, also if the patient has a name that only says that it is unknown.
     */
    private static String displayName(Patient patient) {
        List<HumanName> names = patient.getName().stream().filter(name -> text(name) != null).toList();
        return names.stream()
                .filter(name -> name.getUse() == HumanName.NameUse.OFFICIAL)
                .findFirst()
                .or(() -> names.stream().findFirst())
                .map(PatientSummaryMapper::text)
                .orElse(null);
    }

    /** Null if there is none. */
    private static String text(HumanName name) {
        String text = name.hasText() ? name.getText() : name.getNameAsSingleString();
        return text == null || text.isBlank() ? null : text;
    }

    /** Patients also carry SSNs, passports and licenses, so only identifiers typed "MR" are included. */
    private static List<PatientIdentifier> medicalRecordNumbers(Patient patient, Predicate<Identifier> use) {
        return patient.getIdentifier().stream()
                .filter(identifier -> identifier.getType().hasCoding(IDENTIFIER_TYPE, MEDICAL_RECORD_NUMBER))
                .filter(use)
                .filter(Identifier::hasSystem)
                .filter(Identifier::hasValue)
                .map(identifier -> new PatientIdentifier(identifier.getSystem(), identifier.getValue()))
                .toList();
    }

    /**
     * A link can also lead to a RelatedPerson, to another server, or back to the patient itself. Only a patient who can
     * be opened here is any use to somebody who looks for the right record.
     */
    private static List<String> patientsOnThisServer(List<PatientLinkComponent> links, Patient patient) {
        return links.stream()
                .map(link -> link.getOther().getReferenceElement())
                .filter(id -> "Patient".equals(id.getResourceType()) && !id.isAbsolute())
                .map(IIdType::getIdPart)
                .filter(id -> !id.equals(patient.getIdElement().getIdPart()))
                .distinct()
                .toList();
    }
}
