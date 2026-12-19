package io.github.mirotol.carebridge.fhir;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.hl7.fhir.r4.model.DateType;
import org.hl7.fhir.r4.model.Enumerations.AdministrativeGender;
import org.hl7.fhir.r4.model.HumanName;
import org.hl7.fhir.r4.model.Patient;
import org.junit.jupiter.api.Test;

class PatientSummaryMapperTest {

    private static final String TYPE_SYSTEM = "http://terminology.hl7.org/CodeSystem/v2-0203";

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
                List.of(new PatientIdentifier("http://hospital.example/mrn", "12345"))));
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
                .isEqualTo(new PatientSummary("empty", null, null, null, List.of()));
    }

    private static void addIdentifier(Patient patient, String type, String system, String value) {
        patient.addIdentifier().setSystem(system).setValue(value)
                .getType().addCoding().setSystem(TYPE_SYSTEM).setCode(type);
    }
}
