package io.github.mirotol.carebridge.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Bundle.HTTPVerb;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;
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
import org.springframework.http.HttpStatus;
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
import io.github.mirotol.carebridge.fhir.PatientAddress;
import io.github.mirotol.carebridge.fhir.PatientContact;
import io.github.mirotol.carebridge.fhir.PatientDetails;
import io.github.mirotol.carebridge.fhir.PatientIdentifier;
import io.github.mirotol.carebridge.fhir.PatientMatches;
import io.github.mirotol.carebridge.fhir.PatientSummary;
import io.github.mirotol.carebridge.fhir.Visit;
import io.github.mirotol.carebridge.messaging.InboundMessage;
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
    private static final String MRN = "https://hospital-a.example/mrn";

    /** Parts of the address, the numbers and the email address in the example admission. */
    private static final String[] CONTACT_DETAILS = {"Example Street", "Exampletown", "5550", "ada.example@"};

    /** The race and the ethnicity in the same message, and how US Core calls them. */
    private static final String[] RACE_AND_ETHNICITY = {
            "2028-9", "2106-3", "2186-5", "Asian", "White", "Hispanic", "Latino", "us-core-race", "us-core-ethnicity"};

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
        assertThat(details.addresses()).containsExactly(new PatientAddress("home", null,
                List.of("12 Example Street", "Apt 4", "Exampletown NY 99999", "USA"), null, null));
        assertThat(details.contacts()).extracting(PatientContact::system, PatientContact::use, PatientContact::value)
                .containsExactly(tuple("phone", "home", "+1 212 5550100"), tuple("phone", "mobile", "+1 212 5550102"),
                        tuple("email", "home", "ada.example@example.com"), tuple("phone", "work", "+1 212 5550123 X45"));
        assertThat(details.hasMoreVisits()).isFalse();
        assertThat(details.visits()).singleElement().satisfies(visit -> assertThat(visit).isEqualTo(new Visit(
                visit.resourceId(),
                List.of(new Visit.Number("https://hospital-a.example/visit", "V9001")),
                "in-progress",
                new Visit.Code("http://terminology.hl7.org/CodeSystem/v3-ActCode", "IMP", "inpatient encounter"),
                List.of(),
                "2026-12-19T08:15:00-05:00",
                null)));
        assertThat(output).doesNotContain("Ada", "12345", "V9001").doesNotContain(CONTACT_DETAILS);
        assertThat(jdbc.sql("select a::text from audit_entry a").query(String.class).list())
                .isNotEmpty().allSatisfy(entry -> assertThat(entry).doesNotContain(CONTACT_DETAILS));
    }

    /** A search needs none of it, and an operator gets none of it anywhere. */
    @Test
    void showsWhereToReachAPatientOnlyToASupervisorWhoOpensThePatient() {
        String message = send("adt-a01-admission.hl7", "12345^", "reach-1^", "V9001^", "V-reach-1^",
                "MSG00001", "MSG-reach-1");
        String patient = search("identifier", MRN + "|reach-1").patients().getFirst().resourceId();
        String page = "/api/patients/" + patient;
        assertThat(textOf(http, page, HttpStatus.OK)).contains(CONTACT_DETAILS);

        for (String address : List.of("/api/patients?family=Example", "/api/messages/" + message + "/patients",
                "/api/messages/" + message, page + "/lab-reports", "/api/audit")) {
            assertThat(textOf(http, address, HttpStatus.OK)).as(address).doesNotContain(CONTACT_DETAILS);
        }

        RestTestClient operator = TestLogins.as(Role.OPERATOR, server, jdbc);
        for (String address : List.of(page, page + "/lab-reports", "/api/patients?family=Example",
                "/api/messages/" + message + "/patients", "/api/messages/" + message + "/payload")) {
            assertThat(textOf(operator, address, HttpStatus.FORBIDDEN)).as(address).doesNotContain(CONTACT_DETAILS);
        }
        assertThat(textOf(operator, "/api/messages/" + message, HttpStatus.OK)).doesNotContain(CONTACT_DETAILS);
    }

    /** They are stored, but only the original message shows them, and only to a supervisor. */
    @Test
    void neverShowsTheRaceOrTheEthnicity(CapturedOutput output) {
        String message = send("adt-a01-admission.hl7", "12345^", "race-1^", "V9001^", "V-race-1^",
                "MSG00001", "MSG-race-1");
        // A code that we do not know gives a warning, and the validator's own text about such a problem has the value.
        String unclear = send("adt-a01-admission.hl7", "12345^", "race-2^", "V9001^", "V-race-2^",
                "MSG00001", "MSG-race-2", "2028-9^Asian^HL70005", "ZQ9^Zqxrace^L", "N^Not", "ZQ8^Zqxethnicity^L~N^Not");
        String patient = search("identifier", MRN + "|race-1").patients().getFirst().resourceId();
        String other = search("identifier", MRN + "|race-2").patients().getFirst().resourceId();
        Patient stored = fhir.read().resource(Patient.class).withId(patient).execute();
        assertThat(stored.getExtension()).hasSize(2);
        String[] values = Stream.concat(Stream.of(RACE_AND_ETHNICITY), Stream.of("ZQ9", "ZQ8", "Zqx"))
                .toArray(String[]::new);

        assertThat(textOf(http, "/api/messages/" + unclear, HttpStatus.OK)).contains("PID-10", "PID-22");
        RestTestClient operator = TestLogins.as(Role.OPERATOR, server, jdbc);
        for (String address : List.of("/api/messages", "/api/messages/" + message, "/api/messages/" + unclear,
                "/api/messages/" + message + "/attempts", "/api/messages/" + unclear + "/attempts")) {
            assertThat(textOf(http, address, HttpStatus.OK)).as(address).doesNotContain(values);
            assertThat(textOf(operator, address, HttpStatus.OK)).as(address).doesNotContain(values);
        }
        for (String address : List.of("/api/patients/" + patient, "/api/patients/" + other,
                "/api/patients/" + patient + "/lab-reports", "/api/patients?family=Example",
                "/api/messages/" + message + "/patients")) {
            assertThat(textOf(http, address, HttpStatus.OK)).as(address).doesNotContain(values);
            assertThat(textOf(operator, address, HttpStatus.FORBIDDEN)).as(address).doesNotContain(values);
        }
        String payload = "/api/messages/" + message + "/payload";
        assertThat(textOf(http, payload, HttpStatus.OK)).contains("2028-9^Asian");
        assertThat(textOf(operator, payload, HttpStatus.FORBIDDEN)).doesNotContain(values);

        // The whole audit trail and all problems, as they are stored, and the log.
        assertThat(jdbc.sql("SELECT coalesce(string_agg(entry::text, ' '), '') FROM audit_entry entry")
                .query(String.class).single()).contains(patient).doesNotContain(values);
        assertThat(output).doesNotContain(values);
    }

    private static String textOf(RestTestClient client, String address, HttpStatus expected) {
        return client.get().uri(address).exchange()
                .expectStatus().isEqualTo(expected)
                .expectBody(String.class).returnResult().getResponseBody();
    }

    @Test
    void saysAfterAMergeWhichOfTheTwoRecordsWasReplaced(CapturedOutput output) {
        send("adt-a01-admission.hl7", "12345^", "merge-1^", "V9001^", "V-merge-1^", "MSG00001", "MSG-merge-1");
        String late = send("adt-a01-second-record.hl7",
                "67890^", "merge-2^", "V9004^", "V-merge-2^", "MSG00009", "MSG-merge-2",
                "19700517|F", "19700517|F|||9 Retired Road||(212)555-0199");
        String retired = search("identifier", MRN + "|merge-2").patients().getFirst().resourceId();
        send("adt-a40-merge.hl7", "12345^", "merge-1^", "67890^", "merge-2^", "MSG00010", "MSG-merge-3");

        List<PatientSummary> found = search("identifier", MRN + "|merge-2").patients();

        assertThat(found).hasSize(2);
        PatientSummary survivor = found.stream().filter(patient -> !patient.replaced()).findFirst().orElseThrow();
        assertThat(survivor.medicalRecordNumbers()).containsExactly(new PatientIdentifier(MRN, "merge-1"));
        assertThat(survivor.retiredRecordNumbers()).containsExactly(new PatientIdentifier(MRN, "merge-2"));
        assertThat(survivor.replacedBy()).isEmpty();
        assertThat(find(survivor.resourceId()).visits()).hasSize(2);
        // Each record keeps its own address and numbers.
        assertThat(find(survivor.resourceId()).addresses()).singleElement()
                .satisfies(address -> assertThat(address.lines()).startsWith("12 Example Street"));
        assertThat(find(survivor.resourceId()).contacts()).hasSize(4);

        PatientDetails left = find(retired);
        assertThat(found).contains(left.patient());
        assertThat(left.patient().replaced()).isTrue();
        assertThat(left.patient().replacedBy()).containsExactly(survivor.resourceId());
        assertThat(left.patient().medicalRecordNumbers()).containsExactly(new PatientIdentifier(MRN, "merge-2"));
        assertThat(left.patient().retiredRecordNumbers()).isEmpty();
        assertThat(left.visits()).isEmpty();
        assertThat(left.addresses()).singleElement()
                .satisfies(address -> assertThat(address.lines()).containsExactly("9 Retired Road"));
        assertThat(left.contacts()).extracting(PatientContact::value).containsExactly("(212)555-0199");

        // The message was sent with the number that is retired now.
        http.get().uri("/api/messages/{id}/patients", late).exchange()
                .expectStatus().isOk()
                .expectBody(PatientSummary[].class)
                .value(patients -> assertThat(patients).containsExactly(survivor));
        assertThat(output).doesNotContain("merge-1^", "merge-2^", MRN + "|");
    }

    /** B into A, and A into Z. The server changes the link of B, so that each of the two leads straight to Z. */
    @Test
    void leadsFromEveryRecordOfAChainOfMergesToTheLastOne() {
        for (String number : List.of("chain-A", "chain-B", "chain-Z")) {
            send("adt-a01-admission.hl7",
                    "12345^", number + "^", "V9001^", "V-" + number + "^", "MSG00001", "MSG-" + number);
        }
        String first = search("identifier", MRN + "|chain-B").patients().getFirst().resourceId();
        String second = search("identifier", MRN + "|chain-A").patients().getFirst().resourceId();
        String last = search("identifier", MRN + "|chain-Z").patients().getFirst().resourceId();

        send("adt-a40-merge.hl7", "12345^", "chain-A^", "67890^", "chain-B^", "MSG00010", "MSG-chain-1");
        send("adt-a40-merge.hl7", "12345^", "chain-Z^", "67890^", "chain-A^", "MSG00010", "MSG-chain-2");

        assertThat(find(first).patient().replacedBy()).containsExactly(last);
        assertThat(find(second).patient().replacedBy()).containsExactly(last);
        PatientSummary survivor = find(last).patient();
        assertThat(survivor.replaced()).isFalse();
        assertThat(survivor.medicalRecordNumbers()).containsExactly(new PatientIdentifier(MRN, "chain-Z"));
        assertThat(survivor.retiredRecordNumbers()).containsExactlyInAnyOrder(
                new PatientIdentifier(MRN, "chain-A"), new PatientIdentifier(MRN, "chain-B"));
        assertThat(find(last).visits()).hasSize(3);
    }

    /** Written by another system, and allowed by FHIR. Each record shows only its own link, so this ends. */
    @Test
    void showsLinksInACircleAsTheyAre() {
        String one = create(new Patient());
        String other = create(replacedBy(one, new Patient()));
        fhir.update().resource(replacedBy(other, (Patient) new Patient().setId(one))).execute();

        assertThat(find(one).patient().replacedBy()).containsExactly(other);
        assertThat(find(other).patient().replacedBy()).containsExactly(one);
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
                new PatientSummary(patient, null, null, null, List.of(), List.of(), false, List.of()),
                List.of(),
                List.of(),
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

    /** Sends an example with other numbers, and returns the message's ID. */
    private String send(String file, String... replacements) {
        String message;
        try {
            message = Files.readString(ComposeFile.REPO_ROOT.resolve("fixtures/hl7/" + file));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        for (int i = 0; i < replacements.length; i += 2) {
            message = message.replace(replacements[i], replacements[i + 1]);
        }
        return sender.post().uri("/api/messages/hl7")
                .contentType(MediaType.valueOf("application/hl7-v2")).body(message.getBytes(StandardCharsets.UTF_8))
                .exchange().expectStatus().isCreated()
                .expectBody(InboundMessage.class).returnResult().getResponseBody().id().toString();
    }

    private static Patient replacedBy(String other, Patient patient) {
        patient.addLink().setType(Patient.LinkType.REPLACEDBY).setOther(new Reference("Patient/" + other));
        return patient;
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
