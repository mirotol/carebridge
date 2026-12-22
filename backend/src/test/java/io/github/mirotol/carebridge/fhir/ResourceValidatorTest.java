package io.github.mirotol.carebridge.fhir;

import static io.github.mirotol.carebridge.fhir.TestValidators.BOTH;
import static io.github.mirotol.carebridge.fhir.TestValidators.CONTEXT;
import static io.github.mirotol.carebridge.fhir.TestValidators.NEWER_US_CORE;
import static io.github.mirotol.carebridge.fhir.TestValidators.VALIDATOR;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

import org.hl7.fhir.r4.model.Bundle;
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
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class ResourceValidatorTest {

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
        for (ResourceValidator validator : BOTH) {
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

    /** The FHIR server changes a patient by itself in a merge. */
    @Test
    void removesOnlyAClaimThatIsFalse() {
        for (ResourceValidator validator : BOTH) {
            Patient patient = patient();
            claim(patient, US_CORE + "us-core-patient", "http://example.org/ours");
            Patient before = patient.copy();
            assertThat(validator.removeFalseClaim(patient)).isEmpty();
            assertThat(patient.equalsDeep(before)).as("untouched").isTrue();

            patient.addIdentifier().setValue("Secret");
            assertThat(validator.removeFalseClaim(patient)).hasValueSatisfying(
                    places -> assertThat(places).startsWith("Patient.identifier[1]").doesNotContain("Secret"));
            assertThat(claimsOf(patient)).containsExactly("http://example.org/ours");
            // Nothing is claimed any more, so there is nothing to take back.
            assertThat(validator.removeFalseClaim(patient)).isEmpty();
        }
        // It is on the server already, so breaking base FHIR too is no reason to keep the claim.
        Patient invalid = patient();
        invalid.addContact().setGender(AdministrativeGender.FEMALE);
        claim(invalid, US_CORE + "us-core-patient");
        assertThat(VALIDATOR.removeFalseClaim(invalid)).isPresent();
        assertThat(claimsOf(invalid)).isEmpty();
    }

    /** They come from another system, with race, ethnicity and birth sex, and claim the profile themselves. */
    @ParameterizedTest
    @MethodSource("seedData")
    void agreesWithTheClaimsOfTheSyntheticPatients(Path file) throws IOException {
        Bundle bundle = CONTEXT.newJsonParser().parseResource(Bundle.class, Files.readString(file));
        Patient patient = bundle.getEntry().stream().map(Bundle.BundleEntryComponent::getResource)
                .filter(Patient.class::isInstance).map(Patient.class::cast).findFirst().orElseThrow();
        assertThat(patient.getExtensionByUrl(US_CORE + "us-core-race")).isNotNull();
        assertThat(claimsOf(patient)).contains(US_CORE + "us-core-patient");

        for (ResourceValidator validator : BOTH) {
            assertThat(validator.removeFalseClaim(patient)).isEmpty();
            assertThat(validator.validate(patient)).isEmpty();
        }
    }

    static List<Path> seedData() throws IOException {
        // Gradle runs the tests in the backend folder.
        try (Stream<Path> files = Files.list(Path.of("../fixtures/synthea"))) {
            List<Path> patients =
                    files.filter(file -> file.getFileName().toString().startsWith("20-patient-")).sorted().toList();
            assertThat(patients).hasSize(10);
            return patients;
        }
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

    /** Its package only refers to the lists for these, so CareBridge adds them (ADR 30). */
    @ParameterizedTest
    @CsvSource({
            "us-core-race, ombCategory, urn:oid:2.16.840.1.113883.6.238, 2106-3",
            // Other race.
            "us-core-race, ombCategory, urn:oid:2.16.840.1.113883.6.238, 2131-1",
            "us-core-race, ombCategory, http://terminology.hl7.org/CodeSystem/v3-NullFlavor, UNK",
            "us-core-race, detailed, urn:oid:2.16.840.1.113883.6.238, 2034-7",
            "us-core-race, detailed, urn:oid:2.16.840.1.113883.6.238, 2131-1",
            "us-core-ethnicity, ombCategory, urn:oid:2.16.840.1.113883.6.238, 2135-2",
            "us-core-ethnicity, ombCategory, urn:oid:2.16.840.1.113883.6.238, 2186-5",
            "us-core-ethnicity, ombCategory, http://terminology.hl7.org/CodeSystem/v3-NullFlavor, UNK",
            "us-core-ethnicity, detailed, urn:oid:2.16.840.1.113883.6.238, 2148-5"})
    void acceptsARightRaceOrEthnicity(String extension, String part, String system, String code) {
        for (ResourceValidator validator : BOTH) {
            Patient patient = patient();
            patient.addExtension(raceOrEthnicity(extension, part, new Coding(system, code, null)));

            assertFollows(validator, patient, "us-core-patient");
        }
    }

    /** It costs the claim, but never stops a message, because only US Core has these lists. */
    @ParameterizedTest
    @CsvSource({
            // No such code.
            "us-core-race, ombCategory, urn:oid:2.16.840.1.113883.6.238, 9999-9",
            "us-core-race, detailed, urn:oid:2.16.840.1.113883.6.238, 9999-9",
            "us-core-ethnicity, ombCategory, urn:oid:2.16.840.1.113883.6.238, 9999-9",
            "us-core-ethnicity, detailed, urn:oid:2.16.840.1.113883.6.238, 9999-9",
            // A detail is not a category, and the other way round.
            "us-core-race, ombCategory, urn:oid:2.16.840.1.113883.6.238, 2034-7",
            "us-core-ethnicity, ombCategory, urn:oid:2.16.840.1.113883.6.238, 2148-5",
            "us-core-ethnicity, detailed, urn:oid:2.16.840.1.113883.6.238, 2135-2",
            // An ethnicity is not a race, and the other way round.
            "us-core-race, ombCategory, urn:oid:2.16.840.1.113883.6.238, 2135-2",
            "us-core-race, detailed, urn:oid:2.16.840.1.113883.6.238, 2148-5",
            "us-core-ethnicity, ombCategory, urn:oid:2.16.840.1.113883.6.238, 2106-3",
            // The right code, but from another code system, or the other way round.
            "us-core-race, ombCategory, http://terminology.hl7.org/CodeSystem/v2-0005, 2106-3",
            "us-core-race, ombCategory, http://example.org/races, 2106-3",
            "us-core-race, ombCategory, http://terminology.hl7.org/CodeSystem/v3-NullFlavor, OTH",
            "us-core-ethnicity, ombCategory, http://terminology.hl7.org/CodeSystem/v2-0189, H",
            "us-core-ethnicity, ombCategory, http://terminology.hl7.org/CodeSystem/v3-NullFlavor, NI"})
    void refusesAWrongRaceOrEthnicity(String extension, String part, String system, String code) {
        for (ResourceValidator validator : BOTH) {
            Patient patient = patient();
            patient.addExtension(raceOrEthnicity(extension, part, new Coding(system, code, null)));

            assertThat(validator.validate(patient)).hasValueSatisfying(
                    places -> assertThat(places).startsWith("Patient.extension[0]").doesNotContain(code));
            assertThat(claimsOf(patient)).isEmpty();
        }
    }

    /** CareBridge does not write the birth sex, but another system may. */
    @Test
    void judgesTheBirthSex() {
        for (ResourceValidator validator : BOTH) {
            for (String code : List.of("F", "M", "UNK", "ASKU", "OTH")) {
                Patient patient = patient();
                patient.addExtension(US_CORE + "us-core-birthsex", new CodeType(code));
                assertFollows(validator, patient, "us-core-patient");
            }
            for (String code : List.of("Q", "f", "female")) {
                Patient patient = patient();
                patient.addExtension(US_CORE + "us-core-birthsex", new CodeType(code));
                assertThat(validator.validate(patient)).as(code).contains("Patient.extension[0].value.ofType(code)");
                assertThat(claimsOf(patient)).isEmpty();
            }
        }
    }

    /** The lists are only about the extensions of US Core. */
    @Test
    void doesNotJudgeSuchACodeAnywhereElse() {
        for (ResourceValidator validator : BOTH) {
            Patient patient = patient();
            // "Race" itself, the concept above all others.
            patient.addExtension("http://example.org/asked-about",
                    new Coding("urn:oid:2.16.840.1.113883.6.238", "1000-9", null));

            assertFollows(validator, patient, "us-core-patient");
        }
    }

    @Test
    void demandsATextAndNoMoreThanTheAllowedCategories() {
        var system = "urn:oid:2.16.840.1.113883.6.238";
        for (ResourceValidator validator : BOTH) {
            Patient withoutText = patient();
            withoutText.addExtension().setUrl(US_CORE + "us-core-race")
                    .addExtension("ombCategory", new Coding(system, "2106-3", null));
            assertThat(validator.validate(withoutText)).isPresent();

            Patient two = patient();
            two.addExtension(raceOrEthnicity("us-core-ethnicity", "ombCategory", new Coding(system, "2135-2", null)));
            two.getExtension().getFirst().addExtension("ombCategory", new Coding(system, "2186-5", null));
            assertThat(validator.validate(two)).isPresent();

            Patient twice = patient();
            twice.addExtension(raceOrEthnicity("us-core-race", "ombCategory", new Coding(system, "2106-3", null)));
            twice.addExtension(raceOrEthnicity("us-core-race", "ombCategory", new Coding(system, "2106-3", null)));
            assertThat(validator.validate(twice)).isPresent();
        }
    }

    /**
     * US Core wants the two-letter code of a US state, but its list is only extensible, so any other text is allowed.
     * The package of 6.1.0 has the list, and the one of 9.0.0 does not.
     */
    @ParameterizedTest
    @ValueSource(strings = {"NY", "ON", "Bavaria", "New York", "ny"})
    void allowsAStateThatIsNotInTheListOfUsCore(String state) {
        for (ResourceValidator validator : BOTH) {
            Patient patient = patient();
            patient.addAddress().setCity("Exampletown").setState("NY");
            patient.addAddress().setCity("Exampletown").setState(state);

            assertFollows(validator, patient, "us-core-patient");
            assertThat(patient.getAddress().get(1).getState()).isEqualTo(state);
        }
    }

    @Test
    void stillReportsEverythingElseAboutAPatientWithSuchAState() {
        for (ResourceValidator validator : BOTH) {
            // A code that must be from its list.
            Patient wrongCode = patient();
            wrongCode.addAddress().setState("ON");
            wrongCode.addExtension(US_CORE + "us-core-birthsex", new CodeType("Q"));
            assertThat(validator.validate(wrongCode)).contains("Patient.extension[0].value.ofType(code)");
            assertThat(claimsOf(wrongCode)).isEmpty();

            Patient incomplete = patient();
            incomplete.addAddress().setState("ON");
            incomplete.getIdentifierFirstRep().setSystem(null);
            assertThat(validator.validate(incomplete)).contains("Patient.identifier[0]");
            assertThat(claimsOf(incomplete)).isEmpty();
        }
    }

    @Test
    void stillStopsAPatientWithSuchAStateThatIsNotValidFhir() {
        Patient noSystem = patient();
        noSystem.addTelecom().setValue("5550100");
        // This list is extensible too, but the code system that the coding names does not have the code.
        Patient unknownCode = patient().setMaritalStatus(new CodeableConcept(
                new Coding("http://terminology.hl7.org/CodeSystem/v3-MaritalStatus", "nonsense", null)));

        for (ResourceValidator validator : BOTH) {
            for (Patient patient : List.of(noSystem, unknownCode)) {
                patient.addAddress().setState("ON");

                assertThatExceptionOfType(InvalidResourceException.class)
                        .isThrownBy(() -> validator.validate(patient))
                        .withMessageContaining("Patient.").withMessageNotContaining("address");
            }
        }
    }

    /** CareBridge writes a type for every visit, and says so if it is unknown (ADR 28). */
    @Test
    void reportsAVisitWithoutAType() {
        Encounter visit = visit();
        claim(visit, US_CORE + "us-core-encounter");

        assertThat(VALIDATOR.validate(visit)).contains("Encounter");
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
        other.addExtension(raceOrEthnicity(
                "us-core-race", "ombCategory", new Coding("urn:oid:2.16.840.1.113883.6.238", "Secret", null)));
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

    private static Extension raceOrEthnicity(String name, String part, Coding coding) {
        var extension = new Extension(US_CORE + name);
        extension.addExtension(part, coding);
        extension.addExtension("text", new StringType("As stated"));
        return extension;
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
