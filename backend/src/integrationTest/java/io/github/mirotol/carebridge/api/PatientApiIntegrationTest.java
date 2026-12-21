package io.github.mirotol.carebridge.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.IntStream;

import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Bundle.HTTPVerb;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Resource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.testcontainers.postgresql.PostgreSQLContainer;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import io.github.mirotol.carebridge.ComposeFile;
import io.github.mirotol.carebridge.fhir.FhirStack;
import io.github.mirotol.carebridge.fhir.LabReport;
import io.github.mirotol.carebridge.fhir.LabReports;
import io.github.mirotol.carebridge.fhir.PatientDetails;
import io.github.mirotol.carebridge.fhir.PatientMatches;
import io.github.mirotol.carebridge.fhir.PatientSummary;
import io.github.mirotol.carebridge.fhir.Visit;
import io.github.mirotol.carebridge.security.Role;
import io.github.mirotol.carebridge.security.TestLogins;
import io.github.mirotol.carebridge.security.TestSenders;

/**
 * Looks up patients, their visits and their lab results over HTTP, with a real FHIR server. Each test uses its own patients,
 * so that they can share the server.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "carebridge.retry.poll-interval=1h")
@AutoConfigureRestTestClient
@ExtendWith(OutputCaptureExtension.class)
class PatientApiIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Database {

        @Bean
        @ServiceConnection
        PostgreSQLContainer appDatabase() {
            return new PostgreSQLContainer(ComposeFile.image("app-db"));
        }
    }

    private static final FhirStack FHIR = new FhirStack();
    private static final int LIMIT = 50;

    @DynamicPropertySource
    static void fhirServer(DynamicPropertyRegistry registry) {
        registry.add("carebridge.fhir.base-url", FHIR::baseUrl);
    }

    @BeforeAll
    static void startFhirServer() {
        FHIR.start();
    }

    @AfterAll
    static void stopFhirServer() {
        FHIR.close();
    }

    @Autowired
    private RestTestClient server;

    /** Logged in as a supervisor, who may call every endpoint. Who may call what is in AccessRulesTest. */
    private RestTestClient http;

    /** Sends HL7 with a sender token, as a hospital's system would. */
    private RestTestClient sender;

    @Autowired
    private IGenericClient fhir;

    @Autowired
    private JdbcClient jdbc;

    @BeforeEach
    void logIn() {
        http = TestLogins.as(Role.SUPERVISOR, server, jdbc);
        sender = TestSenders.sender(server, jdbc);
    }

    @Test
    void showsTheVisitOfAnAdmission(CapturedOutput output) throws IOException {
        sender.post().uri("/api/messages/hl7")
                .contentType(MediaType.valueOf("application/hl7-v2"))
                .body(Files.readAllBytes(ComposeFile.REPO_ROOT.resolve("fixtures/hl7/adt-a01-admission.hl7")))
                .exchange().expectStatus().isCreated();
        PatientSummary found = search("identifier", "https://hospital-a.example/mrn|12345").patients().getFirst();

        PatientDetails details = find(found.resourceId());

        assertThat(details.patient()).isEqualTo(found);
        assertThat(details.hasMoreVisits()).isFalse();
        assertThat(details.visits()).singleElement().satisfies(visit -> assertThat(visit).isEqualTo(new Visit(
                visit.resourceId(),
                List.of(new Visit.Number("https://hospital-a.example/visit", "V9001")),
                "in-progress",
                new Visit.Code("http://terminology.hl7.org/CodeSystem/v3-ActCode", "IMP", "inpatient encounter"),
                List.of(),
                "2026-12-19T08:15:00-05:00",
                null)));
        assertThat(output).doesNotContain("Ada", "12345", "V9001");
    }

    @Test
    void showsACorrectedLabResult(CapturedOutput output) throws IOException {
        for (String file : List.of(
                "adt-a01-admission.hl7", "oru-r01-electrolytes.hl7", "oru-r01-electrolytes-correction.hl7")) {
            String message = Files.readString(ComposeFile.REPO_ROOT.resolve("fixtures/hl7/" + file))
                    // Not the patient of the other tests.
                    .replace("12345^", "lab-1^").replace("V9001^", "V-lab-1^").replace("MSG00001", "MSG-lab-1");
            sender.post().uri("/api/messages/hl7")
                    .contentType(MediaType.valueOf("application/hl7-v2")).body(message.getBytes(StandardCharsets.UTF_8))
                    .exchange().expectStatus().isCreated();
        }
        String patient = search("identifier", "https://hospital-a.example/mrn|lab-1").patients().getFirst().resourceId();

        LabReports found = findLabReports(patient);

        assertThat(found.hasMore()).isFalse();
        assertThat(found.reports()).singleElement().satisfies(report -> {
            assertThat(report.name()).isEqualTo("Electrolytes panel");
            assertThat(report.status()).isEqualTo("corrected");
            assertThat(report.results()).extracting(LabReport.Result::test, LabReport.Result::status,
                    result -> result.value().text(), LabReport.Result::flags).contains(
                    tuple("Potassium", "corrected", "4.30 mmol/L", List.of("Normal")));
        });
        assertThat(output).doesNotContain("Potassium", "lab-1^")
                // Not as part of a longer number, such as "Started in 4.307 seconds".
                .doesNotContainPattern("(?<!\\d)4\\.30(?!\\d)");
    }

    @Test
    void listsLabReportsNewestFirstAndSaysWhenThereAreMore() {
        String patient = create(new Patient());
        LocalDate first = LocalDate.parse("2026-01-01");
        createAll(IntStream.range(0, LIMIT).mapToObj(day -> labReport(patient, first.plusDays(day).toString())).toList());
        // Only laboratory reports count.
        var note = labReport(patient, "2026-12-19");
        note.getCategoryFirstRep().getCodingFirstRep().setCode("RAD");
        create(note);

        LabReports full = findLabReports(patient);
        create(labReport(patient, first.minusDays(1).toString()));
        LabReports tooMany = findLabReports(patient);

        assertThat(full.reports()).hasSize(LIMIT).extracting(report -> report.observed().at())
                .startsWith("2026-02-19", "2026-02-18").endsWith("2026-01-01");
        assertThat(full.hasMore()).isFalse();
        assertThat(tooMany.reports()).isEqualTo(full.reports());
        assertThat(tooMany.hasMore()).isTrue();
    }

    @Test
    void doesNotShowTheLabReportsOfAnotherPatient() {
        String patient = create(new Patient());
        create(labReport(create(new Patient()), "2026-12-19"));

        assertThat(findLabReports(patient)).isEqualTo(new LabReports(List.of(), false));
    }

    @Test
    void listsVisitsNewestFirstWithTheirTimesAsRecorded() {
        String patient = create(new Patient());
        // Created in another order than they should be shown in.
        create(visit(patient, "2026-12-18", "2026-12-19"));
        create(visit(patient, null, null));
        create(visit(patient, "2026-12-19T08:15:00-05:00", null));
        create(visit(patient, "2027-01-04T09:00:00.500Z", null));
        // Its clock shows a later time than the visit above, but it started five hours earlier.
        create(visit(patient, "2026-12-19T10:00:00+02:00", "2027-02-01T10:00:00+02:00"));
        create(visit(patient, "2019", null));

        assertThat(find(patient).visits()).extracting(Visit::start).containsExactly(
                "2027-01-04T09:00:00.500Z",
                "2026-12-19T08:15:00-05:00",
                "2026-12-19T10:00:00+02:00",
                "2026-12-18",
                "2019",
                null);
        assertThat(find(patient).visits()).extracting(Visit::end)
                .containsExactly(null, null, "2027-02-01T10:00:00+02:00", "2026-12-19", null, null);
    }

    /** The server accepts this, although base FHIR R4 requires a status and a class. */
    @Test
    void showsAVisitThatHasOnlyAPatient() {
        String patient = create(new Patient());
        var bare = new Encounter();
        bare.getSubject().setReference("Patient/" + patient);
        String id = create(bare);

        assertThat(find(patient)).isEqualTo(new PatientDetails(
                new PatientSummary(patient, null, null, null, List.of()),
                List.of(new Visit(id, List.of(), null, null, List.of(), null, null)),
                false));
    }

    @Test
    void doesNotShowTheVisitsOfAnotherPatient() {
        String patient = create(new Patient());
        String other = create(new Patient());
        String visit = create(visit(patient, "2026-12-19", null));
        create(visit(other, "2026-12-19", null));

        assertThat(find(patient).visits()).extracting(Visit::resourceId).containsExactly(visit);
    }

    /** HAPI would otherwise answer the second search with the result of the first one. */
    @Test
    void showsAVisitThatWasWrittenAMomentAgo() {
        String patient = create(new Patient());
        assertThat(find(patient).visits()).isEmpty();

        String visit = create(visit(patient, "2026-12-19", null));

        assertThat(find(patient).visits()).extracting(Visit::resourceId).containsExactly(visit);
    }

    @Test
    void saysWhenAPatientHasMoreVisitsThanAreShown() {
        String patient = create(new Patient());
        LocalDate first = LocalDate.parse("2026-01-01");
        createAll(IntStream.range(0, LIMIT)
                .mapToObj(day -> visit(patient, first.plusDays(day).toString(), null)).toList());

        PatientDetails full = find(patient);
        create(visit(patient, first.minusDays(1).toString(), null));
        PatientDetails tooMany = find(patient);

        assertThat(full.visits()).hasSize(LIMIT);
        assertThat(full.hasMoreVisits()).isFalse();
        // The oldest visit is the one that is left out.
        assertThat(tooMany.visits()).isEqualTo(full.visits());
        assertThat(tooMany.hasMoreVisits()).isTrue();
    }

    @Test
    void saysWhenMorePatientsMatchThanAreShown() {
        createAll(IntStream.range(0, LIMIT).mapToObj(i -> patient("Crowded")).toList());

        PatientMatches full = search("family", "crowded");
        create(patient("Crowded"));
        PatientMatches tooMany = search("family", "crowded");

        assertThat(full.patients()).hasSize(LIMIT);
        assertThat(full.hasMore()).isFalse();
        assertThat(tooMany.patients()).hasSize(LIMIT).doesNotHaveDuplicates();
        assertThat(tooMany.hasMore()).isTrue();
    }

    @Test
    void doesNotKnowAnUnknownOrDeletedPatient() {
        String deleted = create(new Patient());
        find(deleted);
        fhir.delete().resourceById("Patient", deleted).execute();
        String notAPatient = create(visit(create(new Patient()), "2026-12-19", null));

        for (String id : List.of("no-such-patient", deleted, notAPatient)) {
            for (String path : List.of("/api/patients/{id}", "/api/patients/{id}/lab-reports")) {
                http.get().uri(path, id).exchange()
                        .expectStatus().isNotFound()
                        .expectBody().jsonPath("$.detail").isEqualTo("No patient has this ID");
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"a b", "a|b", "a?_count=1", "a,b", "a_b"})
    void doesNotKnowAnIdThatIsNotPossible(String id) {
        http.get().uri("/api/patients/{id}", id).exchange()
                .expectStatus().isNotFound()
                .expectBody().jsonPath("$.detail").isEqualTo("No patient has this ID");
    }

    private static Patient patient(String familyName) {
        var patient = new Patient();
        patient.addName().setFamily(familyName);
        return patient;
    }

    private static Encounter visit(String patient, String start, String end) {
        var encounter = new Encounter();
        encounter.setStatus(Encounter.EncounterStatus.UNKNOWN);
        encounter.getClass_().setSystem("http://terminology.hl7.org/CodeSystem/v3-ActCode").setCode("AMB");
        encounter.getSubject().setReference("Patient/" + patient);
        if (start != null) {
            encounter.getPeriod().setStartElement(new DateTimeType(start));
        }
        if (end != null) {
            encounter.getPeriod().setEndElement(new DateTimeType(end));
        }
        return encounter;
    }

    private static DiagnosticReport labReport(String patient, String observed) {
        var report = new DiagnosticReport();
        report.setStatus(DiagnosticReport.DiagnosticReportStatus.FINAL);
        report.addCategory().addCoding().setSystem("http://terminology.hl7.org/CodeSystem/v2-0074").setCode("CH");
        report.getCode().setText("Electrolytes");
        report.getSubject().setReference("Patient/" + patient);
        report.setEffective(new DateTimeType(observed));
        return report;
    }

    private String create(Resource resource) {
        return fhir.create().resource(resource).execute().getId().getIdPart();
    }

    private void createAll(List<? extends Resource> resources) {
        var transaction = new Bundle().setType(Bundle.BundleType.TRANSACTION);
        for (Resource resource : resources) {
            transaction.addEntry().setResource(resource)
                    .getRequest().setMethod(HTTPVerb.POST).setUrl(resource.fhirType());
        }
        fhir.transaction().withBundle(transaction).execute();
    }

    private PatientDetails find(String id) {
        return http.get().uri("/api/patients/{id}", id).exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("Cache-Control", "no-store")
                .expectBody(PatientDetails.class).returnResult().getResponseBody();
    }

    private LabReports findLabReports(String patient) {
        return http.get().uri("/api/patients/{id}/lab-reports", patient).exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("Cache-Control", "no-store")
                .expectBody(LabReports.class).returnResult().getResponseBody();
    }

    private PatientMatches search(String parameter, String value) {
        return http.get().uri(uri -> uri.path("/api/patients").queryParam(parameter, "{value}").build(value)).exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("Cache-Control", "no-store")
                .expectBody(PatientMatches.class).returnResult().getResponseBody();
    }
}
