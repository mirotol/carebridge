package io.github.mirotol.carebridge.fhir;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Encounter.EncounterStatus;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.StringType;
import org.junit.jupiter.api.Test;

import ca.uhn.fhir.context.FhirContext;

class ResourceValidatorTest {

    private static final ResourceValidator VALIDATOR = new ResourceValidator(FhirContext.forR4());

    @Test
    void refusesAnEncounterWithoutAClass() {
        var encounter = new Encounter().setStatus(EncounterStatus.INPROGRESS);

        assertThatExceptionOfType(InvalidResourceException.class)
                .isThrownBy(() -> VALIDATOR.requireValid(encounter))
                .withMessageContaining("Encounter");
    }

    @Test
    void acceptsAClassThatFhirHasNoCodeFor() {
        var encounter = new Encounter().setStatus(EncounterStatus.INPROGRESS)
                .setClass_(new Coding("http://terminology.hl7.org/CodeSystem/v2-0004", "B", "Obstetrics"));

        assertThatCode(() -> VALIDATOR.requireValid(encounter)).doesNotThrowAnyException();
    }

    @Test
    void acceptsProfilesAndExtensionsThatWeHaveNoRulesFor() {
        var patient = new Patient();
        patient.getMeta().addProfile("http://hl7.org/fhir/us/core/StructureDefinition/us-core-patient");
        patient.addExtension("http://example.org/favourite-colour", new StringType("blue"));
        patient.addName().setFamily("Example");

        assertThatCode(() -> VALIDATOR.requireValid(patient)).doesNotThrowAnyException();
    }

    @Test
    void neverQuotesTheContent() {
        var patient = new Patient();
        patient.addContact().setId("not valid: Secret");
        patient.getBirthDateElement().setValueAsString("1970-05-17");

        assertThatExceptionOfType(InvalidResourceException.class)
                .isThrownBy(() -> VALIDATOR.requireValid(patient))
                .withMessageNotContaining("Secret").withMessageNotContaining("1970");
    }
}
