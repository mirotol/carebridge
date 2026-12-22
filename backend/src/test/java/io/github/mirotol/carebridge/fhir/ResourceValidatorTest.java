package io.github.mirotol.carebridge.fhir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.DiagnosticReport.DiagnosticReportStatus;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Encounter.EncounterStatus;
import org.hl7.fhir.r4.model.Enumerations.AdministrativeGender;
import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Observation.ObservationStatus;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.PrimitiveType;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.StringType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import ca.uhn.fhir.context.FhirContext;

class ResourceValidatorTest {

    private static final FhirContext CONTEXT = FhirContext.forR4();
    private static final ResourceValidator VALIDATOR = new ResourceValidator(CONTEXT);
    /** The current version. CareBridge does not use it, but what it writes should follow it too. */
    private static final ResourceValidator NEWER_US_CORE =
            new ResourceValidator(CONTEXT, "us-core/hl7.fhir.us.core-9.0.0.tgz");

    private static final String US_CORE = "http://hl7.org/fhir/us/core/StructureDefinition/";
    private static final String SECTIONS = "http://terminology.hl7.org/CodeSystem/v2-0074";

    @Test
    void refusesAnEncounterWithoutAClass() {
        Encounter visit = visit().setClass_(null);

        assertThatExceptionOfType(InvalidResourceException.class)
                .isThrownBy(() -> VALIDATOR.validate(visit))
                .withMessageContaining("Encounter");
        // The same for one that is meant to follow US Core. It then breaks both.
        assertThatExceptionOfType(InvalidResourceException.class)
                .isThrownBy(() -> VALIDATOR.validate(visit.addType(new CodeableConcept().setText("Emergency"))))
                .withMessageContaining("Encounter");
    }

    @Test
    void acceptsAClassThatFhirHasNoCodeFor() {
        Encounter visit = visit()
                .setClass_(new Coding("http://terminology.hl7.org/CodeSystem/v2-0004", "B", "Obstetrics"));

        assertThatCode(() -> VALIDATOR.validate(visit)).doesNotThrowAnyException();
    }

    @Test
    void claimsTheProfileOfWhatFollowsUsCore() {
        for (ResourceValidator validator : List.of(VALIDATOR, NEWER_US_CORE)) {
            assertFollows(validator, patient(), "us-core-patient");
            assertFollows(validator, visit().addType(new CodeableConcept().setText("Emergency")), "us-core-encounter");
            assertFollows(validator, report("LAB"), "us-core-diagnosticreport-lab");
            assertFollows(validator, result(), "us-core-observation-lab");
        }
    }

    @Test
    void claimsAProfileOnce() {
        Patient patient = patient();

        VALIDATOR.validate(patient);
        VALIDATOR.validate(patient);

        assertThat(claimsOf(patient)).containsExactly(US_CORE + "us-core-patient");
    }

    @Test
    void takesBackAClaimThatIsNoLongerTrueAndKeepsTheOthers() {
        Patient patient = patient().setGender(null);
        claim(patient, "http://example.org/ours", US_CORE + "us-core-patient", US_CORE + "us-core-patient|7.0.0");

        assertThat(VALIDATOR.validate(patient)).contains("Patient");
        assertThat(claimsOf(patient))
                .containsExactly("http://example.org/ours", US_CORE + "us-core-patient|7.0.0");

        // The newer version does not demand a gender any more.
        assertThat(NEWER_US_CORE.validate(patient)).isEmpty();
    }

    /** Somebody else added them, so they are no reason to stop a message or to hold back our own claim. */
    @Test
    void doesNotJudgeOtherProfiles() {
        Observation result = result();
        claim(result, "http://example.org/unknown", US_CORE + "us-core-blood-pressure");
        Patient patient = patient();
        patient.addExtension("http://example.org/favourite-colour", new StringType("blue"));

        assertThat(VALIDATOR.validate(result)).isEmpty();
        assertThat(claimsOf(result)).containsExactly("http://example.org/unknown", US_CORE + "us-core-blood-pressure",
                US_CORE + "us-core-observation-lab");
        assertThat(VALIDATOR.validate(patient)).isEmpty();
    }

    /**
     * The package of US Core 6.1.0 does not contain the codes for race and birth sex, so the validator refuses correct
     * ones. That must never stop a message. It does cost the claim, which is a known limit (ADR 27).
     */
    @Test
    void neverStopsAMessageBecauseOfAUsCoreExtension() {
        Patient patient = patient();
        patient.addExtension(race("2106-3"));
        patient.addExtension(US_CORE + "us-core-birthsex", new CodeType("F"));

        assertThat(VALIDATOR.validate(patient)).isPresent();
        assertThat(claimsOf(patient)).isEmpty();
    }

    /** Most messages have no type, and nobody can do anything about a warning on each of them. */
    @Test
    void saysNothingAboutAVisitWithoutAType() {
        Encounter visit = visit();
        claim(visit, US_CORE + "us-core-encounter");

        assertThat(VALIDATOR.validate(visit)).isEmpty();
        assertThat(claimsOf(visit)).isEmpty();
    }

    @Test
    void claimsNoLaboratoryProfileForAnotherService() {
        DiagnosticReport report = report("RAD");
        claim(report, US_CORE + "us-core-diagnosticreport-lab", US_CORE + "us-core-diagnosticreport-note");
        Observation result = result().setCategory(null);

        assertThat(VALIDATOR.validate(report)).isEmpty();
        assertThat(claimsOf(report)).containsExactly(US_CORE + "us-core-diagnosticreport-note");
        assertThat(VALIDATOR.validate(result)).isEmpty();
        assertThat(claimsOf(result)).isEmpty();
    }

    @Test
    void neverQuotesTheContent() {
        Patient patient = patient();
        patient.addContact().setId("not valid: Secret");

        assertThatExceptionOfType(InvalidResourceException.class)
                .isThrownBy(() -> VALIDATOR.validate(patient))
                .withMessageNotContaining("Secret").withMessageNotContaining("1970");

        // The validator's own text about this one has the code in it.
        Patient other = patient();
        other.addExtension(race("Secret"));
        assertThat(VALIDATOR.validate(other).orElseThrow()).startsWith("Patient.extension").doesNotContain("Secret");
    }

    /** So that nobody can replace the rules without it being seen. */
    @ParameterizedTest
    @ValueSource(strings = {"main", "test"})
    void hasTheOfficialPackages(String sources) throws Exception {
        // Gradle runs the tests in the backend folder.
        Path folder = Path.of("src", sources, "resources/us-core");
        String[] expected = Files.readString(folder.resolve("SHA256SUMS")).strip().split(" +");

        byte[] actual = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(folder.resolve(expected[1])));

        assertThat(HexFormat.of().formatHex(actual)).isEqualTo(expected[0]);
    }

    private static void assertFollows(ResourceValidator validator, Resource resource, String profile) {
        assertThat(validator.validate(resource)).as(profile).isEmpty();
        assertThat(claimsOf(resource)).containsExactly(US_CORE + profile);
    }

    private static List<String> claimsOf(Resource resource) {
        return resource.getMeta().getProfile().stream().map(PrimitiveType::getValue).toList();
    }

    private static void claim(Resource resource, String... profiles) {
        for (String profile : profiles) {
            resource.getMeta().addProfile(profile);
        }
    }

    private static Patient patient() {
        var patient = new Patient().setGender(AdministrativeGender.FEMALE);
        patient.addIdentifier().setSystem("https://hospital-a.example/mrn").setValue("1");
        patient.addName().setFamily("Example");
        patient.getBirthDateElement().setValueAsString("1970-05-17");
        return patient;
    }

    private static Extension race(String code) {
        var race = new Extension(US_CORE + "us-core-race");
        race.addExtension("ombCategory", new Coding("urn:oid:2.16.840.1.113883.6.238", code, null));
        race.addExtension("text", new StringType("As stated"));
        return race;
    }

    private static Encounter visit() {
        return new Encounter().setStatus(EncounterStatus.INPROGRESS).setSubject(new Reference("Patient/1"))
                .setClass_(new Coding("http://terminology.hl7.org/CodeSystem/v3-ActCode", "IMP", null));
    }

    private static DiagnosticReport report(String section) {
        var report = new DiagnosticReport().setStatus(DiagnosticReportStatus.REGISTERED)
                .setCode(new CodeableConcept().setText("Electrolytes")).setSubject(new Reference("Patient/1"));
        return report.addCategory(new CodeableConcept(new Coding(SECTIONS, section, null)));
    }

    private static Observation result() {
        return new Observation().setStatus(ObservationStatus.FINAL).setValue(new StringType("clear"))
                .setCode(new CodeableConcept().setText("Appearance")).setSubject(new Reference("Patient/1"))
                .addCategory(new CodeableConcept(new Coding(
                        "http://terminology.hl7.org/CodeSystem/observation-category", "laboratory", null)));
    }
}
