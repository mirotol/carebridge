package io.github.mirotol.carebridge.fhir;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.List;

import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Patient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import ca.uhn.fhir.rest.api.SummaryEnum;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import io.github.mirotol.carebridge.ComposeFile;

/** Runs the real client against a real FHIR server that holds the committed synthetic patients. */
@SpringBootTest(
        classes = {FhirClientConfiguration.class, PatientDirectory.class, LabReportDirectory.class},
        webEnvironment = WebEnvironment.NONE)
class PatientDirectoryIntegrationTest {

    private static final FhirStack STACK = new FhirStack();

    /** A patient in fixtures/synthea. Update this if the dataset is regenerated with another seed. */
    private static final String PATIENT_ID = "73ce888a-1c46-3680-1655-5a982efc222d";
    private static final PatientIdentifier PATIENT_MRN =
            new PatientIdentifier("http://hospital.smarthealthit.org", PATIENT_ID);
    private static final PatientSummary PATIENT = new PatientSummary(
            PATIENT_ID, "Ms. Raye931 Charline650 Koss676", "1960-06-03", "female", List.of(PATIENT_MRN),
            List.of(), false, List.of());

    @Autowired
    private PatientDirectory directory;

    @Autowired
    private LabReportDirectory labReports;

    @Autowired
    private IGenericClient client;

    @DynamicPropertySource
    static void fhirServer(DynamicPropertyRegistry registry) {
        registry.add("carebridge.fhir.base-url", STACK::baseUrl);
    }

    @BeforeAll
    static void startAndSeed() throws Exception {
        STACK.start();
        seed();
    }

    @AfterAll
    static void stop() {
        STACK.close();
    }

    @Test
    void findsAPatientByMedicalRecordNumber() {
        assertThat(directory.findByIdentifier(PATIENT_MRN)).isEqualTo(new PatientMatches(List.of(PATIENT), false));
    }

    @Test
    void doesNotMatchTheSameValueFromAnotherSystem() {
        assertThat(directory.findByIdentifier(new PatientIdentifier("http://other.example/mrn", PATIENT_ID)).patients())
                .isEmpty();
    }

    @Test
    void findsPatientsByTheStartOfTheFamilyNameIgnoringCase() {
        assertThat(directory.findByFamilyName("koss").patients())
                .extracting(PatientSummary::resourceId)
                .containsExactly(PATIENT_ID);
    }

    @Test
    void returnsNothingForAnUnknownName() {
        assertThat(directory.findByFamilyName("Nosuchfamily")).isEqualTo(new PatientMatches(List.of(), false));
    }

    @Test
    void showsAPatientWithEveryVisit() {
        PatientDetails details = directory.find(PATIENT_ID).orElseThrow();

        assertThat(details.patient()).isEqualTo(PATIENT);
        assertThat(details.hasMoreVisits()).isFalse();
        assertThat(details.visits()).hasSize(33)
                .isSortedAccordingTo(Comparator.comparing(
                        (Visit visit) -> OffsetDateTime.parse(visit.start()).toInstant()).reversed())
                .allSatisfy(visit -> {
                    // This data has a text for every type, but only a code for the class.
                    assertThat(visit.types()).isNotEmpty().allSatisfy(type -> assertThat(type.text()).isNotBlank());
                    assertThat(visit.visitClass().code()).isNotBlank();
                    assertThat(visit.visitClass().display()).isNull();
                });
    }

    /** This data also has reports for the notes of doctors and for questionnaires: 91 for this patient in all. */
    @Test
    void showsOnlyTheLaboratoryReportsOfAPatient() {
        LabReports found = labReports.findByPatient(PATIENT_ID).orElseThrow();

        // The patient has 54 laboratory reports.
        assertThat(found.reports()).hasSize(PatientDirectory.MAX_RESULTS)
                .isSortedAccordingTo(Comparator.comparing(
                        (LabReport report) -> OffsetDateTime.parse(report.observed().at()).toInstant()).reversed())
                .allSatisfy(report -> assertThat(report.results()).isNotEmpty().allSatisfy(result -> {
                    assertThat(result.found()).isTrue();
                    assertThat(result.test()).isNotBlank();
                    assertThat(result.value().text()).isNotBlank();
                }));
        assertThat(found.hasMore()).isTrue();
    }

    @Test
    void seedingAgainCreatesNoDuplicates() throws Exception {
        seed();

        Bundle count = client.search().forResource(Patient.class)
                .summaryMode(SummaryEnum.COUNT).returnBundle(Bundle.class).execute();
        long patientFiles = fixtures().stream()
                .filter(file -> file.getFileName().toString().startsWith("20-patient-")).count();
        assertThat(count.getTotal()).isEqualTo((int) patientFiles);
    }

    @Test
    void encountersReferToTheirPatient() {
        Bundle encounters = client.search().forResource(Encounter.class)
                .where(Encounter.PATIENT.hasId(PATIENT_ID)).returnBundle(Bundle.class).execute();

        assertThat(encounters.getEntry()).isNotEmpty().allSatisfy(entry ->
                assertThat(((Encounter) entry.getResource()).getSubject().getReference())
                        .isEqualTo("Patient/" + PATIENT_ID));
    }

    /**
     * Posts the files byte for byte, as scripts/seed.sh does. Parsing them with HAPI first would
     * replace each resource ID with the entry's fullUrl (urn:uuid:...).
     */
    private static void seed() throws Exception {
        try (HttpClient http = HttpClient.newHttpClient()) {
            for (Path file : fixtures()) {
                var request = HttpRequest.newBuilder(URI.create(STACK.baseUrl()))
                        .header("Content-Type", "application/fhir+json")
                        .POST(HttpRequest.BodyPublishers.ofFile(file))
                        .build();
                var response = http.send(request, BodyHandlers.ofString());
                assertThat(response.statusCode()).as("%s: %s", file.getFileName(), response.body()).isEqualTo(200);
            }
        }
    }

    private static List<Path> fixtures() throws IOException {
        try (var paths = Files.list(ComposeFile.REPO_ROOT.resolve("fixtures/synthea"))) {
            return paths.filter(path -> path.toString().endsWith(".json")).sorted().toList();
        }
    }
}
