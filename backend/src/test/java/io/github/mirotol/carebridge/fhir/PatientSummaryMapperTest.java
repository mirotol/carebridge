package io.github.mirotol.carebridge.fhir;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.DateType;
import org.hl7.fhir.r4.model.Enumerations.AdministrativeGender;
import org.hl7.fhir.r4.model.HumanName;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Identifier.IdentifierUse;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Patient.LinkType;
import org.hl7.fhir.r4.model.Reference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class PatientSummaryMapperTest {

    private static final String TYPE_SYSTEM = "http://terminology.hl7.org/CodeSystem/v2-0203";
    private static final String ABSENT_REASON = "http://hl7.org/fhir/StructureDefinition/data-absent-reason";

    @Test
    void mapsACompletePatient() {
        Patient patient = new Patient();
        patient.setId("Patient/abc/_history/3");
        patient.addName().setUse(HumanName.NameUse.OFFICIAL).setFamily("Example").addGiven("Ada").addGiven("M");
        patient.setGender(AdministrativeGender.FEMALE);
        patient.setBirthDateElement(new DateType("1970-05-17"));
        addIdentifier(patient, "MR", "http://hospital.example/mrn", "12345");

        assertThat(PatientSummaryMapper.toSummary(patient)).isEqualTo(new PatientSummary(
                "abc", "Ada M Example", "1970-05-17", "female",
                List.of(new PatientIdentifier("http://hospital.example/mrn", "12345")), List.of(), false, List.of()));
    }

    @Test
    void keepsAPartialBirthDateAsWritten() {
        Patient patient = new Patient();
        patient.setBirthDateElement(new DateType("1970"));

        assertThat(PatientSummaryMapper.toSummary(patient).birthDate()).isEqualTo("1970");
    }

    @Test
    void prefersTheOfficialName() {
        Patient patient = new Patient();
        patient.addName().setUse(HumanName.NameUse.MAIDEN).setFamily("Before");
        patient.addName().setUse(HumanName.NameUse.OFFICIAL).setFamily("Current");

        assertThat(PatientSummaryMapper.toSummary(patient).name()).isEqualTo("Current");
    }

    /** As CareBridge writes it if no message has a name (ADR 28). It must not look like a name that is empty. */
    @Test
    void treatsANameThatIsMarkedAsUnknownAsNone() {
        Patient patient = new Patient();
        patient.addName().addExtension(ABSENT_REASON, new CodeType("unknown"));
        assertThat(PatientSummaryMapper.toSummary(patient).name()).isNull();

        patient.getNameFirstRep().setUse(HumanName.NameUse.OFFICIAL);
        patient.addName().setUse(HumanName.NameUse.MAIDEN).setFamily("Before");
        assertThat(PatientSummaryMapper.toSummary(patient).name()).isEqualTo("Before");
    }

    @Test
    void acceptsAGenderThatIsOnlyAnExtension() {
        Patient patient = new Patient();
        patient.getGenderElement().addExtension(ABSENT_REASON, new CodeType("masked"));

        assertThat(PatientSummaryMapper.toSummary(patient).gender()).isNull();
    }

    @Test
    void includesOnlyMedicalRecordNumbers() {
        Patient patient = new Patient();
        addIdentifier(patient, "SS", "http://hl7.org/fhir/sid/us-ssn", "999-00-0000");
        addIdentifier(patient, "MR", "http://hospital-a.example/mrn", "12345");
        addIdentifier(patient, "MR", "http://hospital-b.example/mrn", "12345");

        assertThat(PatientSummaryMapper.toSummary(patient).medicalRecordNumbers()).containsExactly(
                new PatientIdentifier("http://hospital-a.example/mrn", "12345"),
                new PatientIdentifier("http://hospital-b.example/mrn", "12345"));
    }

    @Test
    void acceptsAPatientWithNoDetails() {
        Patient patient = new Patient();
        patient.setId("empty");

        assertThat(PatientSummaryMapper.toSummary(patient))
                .isEqualTo(new PatientSummary("empty", null, null, null, List.of(), List.of(), false, List.of()));
    }

    @Test
    void keepsRetiredRecordNumbersApart() {
        Patient patient = new Patient();
        addIdentifier(patient, "MR", "http://hospital.example/mrn", "67890").setUse(IdentifierUse.OLD);
        addIdentifier(patient, "MR", "http://hospital.example/mrn", "12345").setUse(IdentifierUse.USUAL);
        addIdentifier(patient, "SS", "http://hl7.org/fhir/sid/us-ssn", "999-00-0000").setUse(IdentifierUse.OLD);

        PatientSummary summary = PatientSummaryMapper.toSummary(patient);

        assertThat(summary.medicalRecordNumbers())
                .containsExactly(new PatientIdentifier("http://hospital.example/mrn", "12345"));
        assertThat(summary.retiredRecordNumbers())
                .containsExactly(new PatientIdentifier("http://hospital.example/mrn", "67890"));
        // This is the patient who stayed.
        assertThat(summary.replaced()).isFalse();
    }

    @Test
    void namesEveryPatientWhoHasReplacedThisOneOnce() {
        Patient patient = new Patient();
        for (String other : List.of("Patient/a", "Patient/b/_history/2", "Patient/a")) {
            patient.addLink().setType(LinkType.REPLACEDBY).setOther(new Reference(other));
        }

        PatientSummary summary = PatientSummaryMapper.toSummary(patient);

        assertThat(summary.replaced()).isTrue();
        assertThat(summary.replacedBy()).containsExactly("a", "b");
    }

    /** FHIR allows all of these. The record must not be used in any case, but there is nobody here to show instead. */
    @ParameterizedTest
    @ValueSource(strings = {"RelatedPerson/a", "https://elsewhere.example/fhir/Patient/a", "Patient/self", "#a",
            "urn:uuid:c757873d-ec9a-4326-a141-556f43239520", ""})
    void saysThatAPatientWasReplacedAlsoIfTheLinkLeadsToNobodyHere(String other) {
        Patient patient = new Patient();
        patient.setId("Patient/self/_history/3");
        patient.addLink().setType(LinkType.REPLACEDBY).setOther(new Reference(other));

        PatientSummary summary = PatientSummaryMapper.toSummary(patient);

        assertThat(summary.replaced()).isTrue();
        assertThat(summary.replacedBy()).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = LinkType.class, names = {"REPLACES", "REFER", "SEEALSO"})
    void doesNotCallAPatientWithAnotherLinkReplaced(LinkType type) {
        Patient patient = new Patient();
        patient.addLink().setType(type).setOther(new Reference("Patient/a"));

        assertThat(PatientSummaryMapper.toSummary(patient).replaced()).isFalse();
        assertThat(PatientSummaryMapper.toSummary(patient).replacedBy()).isEmpty();
    }

    /** Hospitals also do that with patients who have not come for a long time, or who have died. */
    @Test
    void doesNotCallAPatientReplacedWhoIsOnlyNotActive() {
        assertThat(PatientSummaryMapper.toSummary(new Patient().setActive(false)).replaced()).isFalse();
    }

    private static Identifier addIdentifier(Patient patient, String type, String system, String value) {
        Identifier identifier = patient.addIdentifier().setSystem(system).setValue(value);
        identifier.getType().addCoding().setSystem(TYPE_SYSTEM).setCode(type);
        return identifier;
    }
}
