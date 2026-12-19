package io.github.mirotol.carebridge.mapping;

import static org.assertj.core.api.Assertions.assertThat;

import org.hl7.fhir.r4.model.Encounter.EncounterStatus;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class PatientClassCodesTest {

    private static final String V3_ACT_CODE = "http://terminology.hl7.org/CodeSystem/v3-ActCode";
    private static final String V2_0004 = "http://terminology.hl7.org/CodeSystem/v2-0004";

    @ParameterizedTest
    @CsvSource({
            "E, EMER,  INPROGRESS",
            "I, IMP,   INPROGRESS",
            "O, AMB,   INPROGRESS",
            "P, PRENC, PLANNED"})
    void translatesClassesThatFhirHasACodeFor(String code, String expectedClass, EncounterStatus expectedStatus) {
        assertThat(PatientClassCodes.toPatientClass(code)).hasValueSatisfying(patientClass -> {
            assertThat(patientClass.encounterClass().getSystem()).isEqualTo(V3_ACT_CODE);
            assertThat(patientClass.encounterClass().getCode()).isEqualTo(expectedClass);
            assertThat(patientClass.status()).isEqualTo(expectedStatus);
        });
    }

    /** FHIR has no matching code for these, so the official map keeps the v2 code and its own system. */
    @ParameterizedTest
    @CsvSource({
            "R, INPROGRESS",
            "B, INPROGRESS",
            "C, INPROGRESS",
            "N, INPROGRESS",
            "U, UNKNOWN"})
    void keepsTheOriginalCodeForTheRest(String code, EncounterStatus expectedStatus) {
        assertThat(PatientClassCodes.toPatientClass(code)).hasValueSatisfying(patientClass -> {
            assertThat(patientClass.encounterClass().getSystem()).isEqualTo(V2_0004);
            assertThat(patientClass.encounterClass().getCode()).isEqualTo(code);
            assertThat(patientClass.status()).isEqualTo(expectedStatus);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"X", "i", "Inpatient", ""})
    void doesNotGuess(String code) {
        assertThat(PatientClassCodes.toPatientClass(code)).isEmpty();
    }
}
