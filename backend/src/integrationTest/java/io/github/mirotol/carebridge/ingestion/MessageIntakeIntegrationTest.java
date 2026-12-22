package io.github.mirotol.carebridge.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.DiagnosticReport.DiagnosticReportStatus;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Resource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.testcontainers.postgresql.PostgreSQLContainer;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.api.CacheControlDirective;
import io.github.mirotol.carebridge.ComposeFile;
import io.github.mirotol.carebridge.fhir.FhirStack;
import io.github.mirotol.carebridge.messaging.Claim;
import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageStatus;
import io.github.mirotol.carebridge.messaging.MessageStore;
import io.github.mirotol.carebridge.messaging.MessageType;
import io.github.mirotol.carebridge.messaging.PatientWrites;
import io.github.mirotol.carebridge.messaging.ProcessingAttempt;
import io.github.mirotol.carebridge.messaging.ProcessingAttempt.Outcome;
import io.github.mirotol.carebridge.security.Role;
import io.github.mirotol.carebridge.security.TestLogins;
import io.github.mirotol.carebridge.security.TestSenders;

/** Sends messages over HTTP to the running application, with a real database and a real FHIR server. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
class MessageIntakeIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Database {

        @Bean
        @ServiceConnection
        PostgreSQLContainer appDatabase() {
            return new PostgreSQLContainer(ComposeFile.image("app-db"));
        }
    }

    private static final String ORDER_SYSTEM = "https://hospital-a.example/lab1/order";
    private static final FhirStack FHIR = new FhirStack();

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
    private MessageIntake intake;

    @Autowired
    private MessageStore messages;

    @Autowired
    private JdbcClient jdbc;

    @BeforeEach
    void logIn() {
        http = TestLogins.as(Role.SUPERVISOR, server, jdbc);
        sender = TestSenders.sender(server, jdbc);
    }

    @Test
    void savesAMessageAndLetsTheSenderLookItUp() {
        byte[] admission = admission("LOOKUP-1");

        InboundMessage accepted = send(admission, HttpStatus.CREATED);

        assertThat(accepted.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(accepted.type()).isEqualTo(MessageType.ADMISSION);
        assertThat(accepted.source()).isEqualTo("hospital-a");
        assertThat(accepted.controlId()).isEqualTo("LOOKUP-1");
        assertThat(lookUp(accepted.id())).isEqualTo(accepted);
        assertThat(storedPayload(accepted.id())).isEqualTo(admission);
        assertThat(attempts(accepted.id())).singleElement().satisfies(attempt -> {
            assertThat(attempt.number()).isEqualTo(1);
            assertThat(attempt.startedAt()).isEqualTo(accepted.receivedAt());
            assertThat(attempt.finishedAt()).isAfter(attempt.startedAt());
            assertThat(attempt.outcome()).isEqualTo(Outcome.SUCCEEDED);
            assertThat(attempt.reason()).isNull();
        });
    }

    @Test
    void finishesAMessageThatACrashLeftBehind() {
        // Saved, but never processed. The lease of the attempt that died is already over.
        UUID id = messages.save(admission("CRASH-1"), Duration.ZERO).messageId();

        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(lookUp(id).status()).isEqualTo(MessageStatus.SUCCEEDED));

        assertThat(attempts(id)).extracting(ProcessingAttempt::outcome).containsExactly(null, Outcome.SUCCEEDED);
    }

    @Test
    void keepsARejectedMessageAndTheReasons() {
        byte[] noRecordNumber = changed(admission("REJECT-1"), "12345^^^HOSP_A^MR", "");

        InboundMessage rejected = send(noRecordNumber, HttpStatus.UNPROCESSABLE_CONTENT);

        assertThat(rejected.status()).isEqualTo(MessageStatus.REJECTED);
        assertThat(rejected.issues()).singleElement()
                .extracting(MessageIssue::location).isEqualTo("PID-3");
        assertThat(lookUp(rejected.id())).isEqualTo(rejected);
        assertThat(storedPayload(rejected.id())).isEqualTo(noRecordNumber);
        assertThat(attempts(rejected.id())).extracting(ProcessingAttempt::outcome).containsExactly(Outcome.REJECTED);
    }

    @Test
    void neverUsesATrainingMessage() {
        byte[] training = changed(admissionOf("TRAINING"), "|P|2.5.1", "|T|2.5.1");

        InboundMessage rejected = send(training, HttpStatus.UNPROCESSABLE_CONTENT);

        assertThat(rejected.status()).isEqualTo(MessageStatus.REJECTED);
        assertThat(rejected.issues()).singleElement().extracting(MessageIssue::location).isEqualTo("MSH-11");
        assertThat(storedPayload(rejected.id())).isEqualTo(training);
        http.get().uri(uri -> uri.path("/api/patients")
                        .queryParam("identifier", "https://hospital-a.example/mrn|TRAINING").build())
                .exchange().expectStatus().isOk().expectBody().json("{\"patients\": [], \"hasMore\": false}");
    }

    /** Every field can be read here, but one has a value that means nothing in FHIR. */
    @Test
    void rejectsAMessageThatCannotBeMapped() {
        byte[] noSuchClass = changed(admission("REJECT-2"), "PV1|1|I|", "PV1|1|?|");

        InboundMessage rejected = send(noSuchClass, HttpStatus.UNPROCESSABLE_CONTENT);

        assertThat(rejected.status()).isEqualTo(MessageStatus.REJECTED);
        assertThat(rejected.issues()).singleElement()
                .extracting(MessageIssue::location).isEqualTo("PV1-2");
        assertThat(attempts(rejected.id())).extracting(ProcessingAttempt::outcome).containsExactly(Outcome.REJECTED);
    }

    /** The example messages, exactly as in the repository. */
    @Test
    void writesLabResultsAndTheirCorrection() {
        send(admission("LAB-ADMISSION"), HttpStatus.CREATED);

        InboundMessage original = send(fixture("oru-r01-electrolytes.hl7"), HttpStatus.CREATED);
        assertThat(original.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(original.type()).isEqualTo(MessageType.LAB_RESULTS);
        assertThat(original.source()).isEqualTo("hospital-a-lab");
        assertThat(original.issues()).isEmpty();
        assertThat(potassium("L26-1001")).isEqualTo("final 5.30");

        InboundMessage correction = send(fixture("oru-r01-electrolytes-correction.hl7"), HttpStatus.CREATED);
        assertThat(correction.issues()).isEmpty();
        assertThat(potassium("L26-1001")).isEqualTo("corrected 4.30");
        DiagnosticReport report = only(DiagnosticReport.class, ORDER_SYSTEM, "L26-1001");
        assertThat(report.getStatus()).isEqualTo(DiagnosticReportStatus.CORRECTED);
        assertThat(report.getResult()).hasSize(4);

        // An exact repeat of the original is not a new message, so it cannot bring the old value back.
        assertThat(send(fixture("oru-r01-electrolytes.hl7"), HttpStatus.CREATED)).isEqualTo(original);
        assertThat(duplicatesOf(original.id())).isEqualTo(1);
        assertThat(potassium("L26-1001")).isEqualTo("corrected 4.30");

        assertThat(send(fixture("oru-r01-other-value-types.hl7"), HttpStatus.CREATED).issues()).isEmpty();
    }

    /** The example messages in the order of their events, for a patient of their own. */
    @Test
    void writesAnAdmissionADischargeAndAnUpdate() {
        send(admissionOf("EVENTS"), HttpStatus.CREATED);

        InboundMessage discharge = send(exampleOf("adt-a03-discharge.hl7", "EVENTS"), HttpStatus.CREATED);
        assertThat(discharge.type()).isEqualTo(MessageType.DISCHARGE);
        assertThat(discharge.issues()).isEmpty();

        InboundMessage update = send(exampleOf("adt-a08-new-name.hl7", "EVENTS"), HttpStatus.CREATED);
        assertThat(update.type()).isEqualTo(MessageType.PATIENT_UPDATE);
        assertThat(update.issues()).isEmpty();
        assertThat(lookUp(update.id())).isEqualTo(update);

        Encounter visit = only(Encounter.class, "https://hospital-a.example/visit", "EVENTS");
        assertThat(visit.getStatus()).isEqualTo(Encounter.EncounterStatus.FINISHED);
        assertThat(visit.getPeriod().getEndElement().getValueAsString()).isEqualTo("2026-12-19T16:40:00-05:00");
    }

    /** ADR 18. The example admission was recorded on the day before the update, and arrives after it. */
    @Test
    void doesNotBringBackAnOldAddressOrNumberWithALateMessage() {
        byte[] update = changed(exampleOf("adt-a08-new-name.hl7", "MOVED"), "MSG00005", "MOVED-A08");
        send(changed(update, "19700517|F", "19700517|F|||7 Sample Road^^Exampletown||\"\"|^WPN^PH^^1^212^5550124"),
                HttpStatus.CREATED);

        InboundMessage late = send(admissionOf("MOVED"), HttpStatus.CREATED);

        assertThat(late.issues()).extracting(MessageIssue::code, MessageIssue::location)
                .contains(tuple(MessageIssue.Code.SUPERSEDED, "PID"));
        Patient patient = only(Patient.class, "https://hospital-a.example/mrn", "MOVED");
        assertThat(patient.getAddress()).singleElement()
                .satisfies(address -> assertThat(address.getLine().getFirst().getValue()).isEqualTo("7 Sample Road"));
        assertThat(patient.getTelecom()).singleElement()
                .satisfies(contact -> assertThat(contact.getValue()).isEqualTo("+1 212 5550124"));
        assertThat(patient.getMeta().getVersionId()).isEqualTo("1");
    }

    @Test
    void opensAVisitAgainWhenItsDischargeIsCancelled() {
        send(changed(exampleOf("adt-a03-discharge.hl7", "UNDONE"), "MSG00004", "UNDONE-1"), HttpStatus.CREATED);

        InboundMessage cancelled = send(exampleOf("adt-a13-cancel-discharge.hl7", "UNDONE"), HttpStatus.CREATED);

        assertThat(cancelled.type()).isEqualTo(MessageType.DISCHARGE_CANCELLED);
        assertThat(cancelled.issues()).isEmpty();
        assertThat(lookUp(cancelled.id())).isEqualTo(cancelled);
        Encounter visit = only(Encounter.class, "https://hospital-a.example/visit", "UNDONE");
        assertThat(visit.getStatus()).isEqualTo(Encounter.EncounterStatus.INPROGRESS);
        assertThat(visit.getPeriod().hasEnd()).isFalse();
    }

    @Test
    void cancelsAVisitWhenItsAdmissionIsCancelled() {
        send(changed(exampleOf("adt-a01-admission.hl7", "NOSTAY"), "MSG00001", "NOSTAY-1"), HttpStatus.CREATED);

        InboundMessage cancelled = send(exampleOf("adt-a11-cancel-admission.hl7", "NOSTAY"), HttpStatus.CREATED);

        assertThat(cancelled.type()).isEqualTo(MessageType.ADMISSION_CANCELLED);
        assertThat(cancelled.issues()).isEmpty();
        assertThat(lookUp(cancelled.id())).isEqualTo(cancelled);
        Encounter visit = only(Encounter.class, "https://hospital-a.example/visit", "NOSTAY");
        assertThat(visit.getStatus()).isEqualTo(Encounter.EncounterStatus.CANCELLED);
        assertThat(visit.getPeriod().hasEnd()).isFalse();
    }

    /** ADR 23. The update is rejected, a supervisor approves it, and the FHIR server gets the new birth date. */
    @Test
    void writesAnUpdateWithAnotherBirthDateOnceASupervisorApprovesIt() {
        send(admissionOf("BIRTH"), HttpStatus.CREATED);
        InboundMessage update = send(changed(exampleOf("adt-a08-corrected-birth-date.hl7", "BIRTH"),
                "MSG00006", "BIRTH-A08"), HttpStatus.UNPROCESSABLE_CONTENT);
        assertThat(update.issues()).extracting(MessageIssue::location).containsExactly("PID-7");
        long lastEntry = lastAuditEntry();

        InboundMessage approved = http.post().uri("/api/messages/{id}/birth-date-approval", update.id()).exchange()
                .expectStatus().isOk()
                .expectBody(InboundMessage.class).returnResult().getResponseBody();

        assertThat(approved.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(approved.issues()).isEmpty();
        Patient patient = only(Patient.class, "https://hospital-a.example/mrn", "BIRTH");
        assertThat(patient.getBirthDateElement().getValueAsString()).isEqualTo("1970-07-15");
        assertThat(patient.getNameFirstRep().getFamily()).isEqualTo("Married");
        assertThat(attempts(update.id())).extracting(ProcessingAttempt::outcome, ProcessingAttempt::birthDateApprovedBy)
                .containsExactly(tuple(Outcome.REJECTED, null), tuple(Outcome.SUCCEEDED, "test-supervisor"));
        assertThat(jdbc.sql("""
                        select concat_ws(' ', event, actor_type, actor_name, message_id, patient_id, detail)
                        from audit_entry where id > :last order by id
                        """)
                .param("last", lastEntry).query(String.class).list())
                .containsExactly("BIRTH_DATE_APPROVED USER test-supervisor " + update.id() + " "
                        + patient.getIdElement().getIdPart());

        // Once is enough: the message is no longer rejected.
        http.post().uri("/api/messages/{id}/birth-date-approval", update.id()).exchange()
                .expectStatus().isEqualTo(HttpStatus.CONFLICT)
                .expectBody().jsonPath("$.detail").isEqualTo("Only a rejected message can be approved");
    }

    @Test
    void refusesToReplaceAFinalResultWithoutACorrection() {
        send(admissionOf("SILENT"), HttpStatus.CREATED);
        send(labResults("SILENT", "SILENT-1"), HttpStatus.CREATED);

        InboundMessage refused = send(changed(labResults("SILENT", "SILENT-2"), "|5.30|", "|4.30|"),
                HttpStatus.UNPROCESSABLE_CONTENT);

        assertThat(refused.status()).isEqualTo(MessageStatus.REJECTED);
        assertThat(refused.issues()).singleElement().satisfies(issue -> {
            assertThat(issue.code()).isEqualTo(MessageIssue.Code.CONFLICTING_RESULT);
            assertThat(issue.location()).isEqualTo("OBX[2]-11");
        });
        assertThat(lookUp(refused.id())).isEqualTo(refused);
        assertThat(potassium("SILENT")).isEqualTo("final 5.30");
    }

    @Test
    void rejectsLabResultsUnderAControlIdThatWasUsedForOthers() {
        send(admissionOf("LAB-REUSE"), HttpStatus.CREATED);
        InboundMessage first = send(labResults("LAB-REUSE", "LAB-REUSE-1"), HttpStatus.CREATED);
        byte[] correction = changed(labResults("LAB-REUSE", "LAB-REUSE-1"), "|5.30|mmol/L^^UCUM|3.50-5.10|H|||F",
                "|4.30|mmol/L^^UCUM|3.50-5.10|N|||C");

        InboundMessage conflict = send(correction, HttpStatus.CONFLICT);

        assertThat(conflict.duplicateOf()).isEqualTo(first.id());
        assertThat(conflict.issues()).extracting(MessageIssue::code)
                .containsExactly(MessageIssue.Code.REUSED_CONTROL_ID);
        assertThat(potassium("LAB-REUSE")).isEqualTo("final 5.30");
    }

    @Test
    void keepsResultsWhosePatientIsMissingUntilSomebodyRetriesThem() {
        InboundMessage failed = send(labResults("LAB-EARLY", "LAB-EARLY-1"), HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(failed.status()).isEqualTo(MessageStatus.FAILED);
        assertThat(failed.issues()).extracting(MessageIssue::code)
                .containsExactly(MessageIssue.Code.UNKNOWN_PATIENT);
        assertThat(send(labResults("LAB-EARLY", "LAB-EARLY-1"), HttpStatus.INTERNAL_SERVER_ERROR)).isEqualTo(failed);

        send(admissionOf("LAB-EARLY"), HttpStatus.CREATED);
        http.post().uri("/api/messages/{id}/retry", failed.id()).exchange().expectStatus().isOk();

        InboundMessage written = lookUp(failed.id());
        assertThat(written.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(written.issues()).isEmpty();
        assertThat(potassium("LAB-EARLY")).isEqualTo("final 5.30");
    }

    @Test
    void acceptsResultsThatHaveToWaitForAnEarlierMessage() {
        send(admissionOf("LAB-WAIT"), HttpStatus.CREATED);
        Claim earlier = messages.save(admission("LAB-WAIT-2"), Duration.ofMinutes(5));
        messages.recordReading(earlier, MessageType.ADMISSION, "hospital-a", "LAB-WAIT-2",
                new PatientWrites("https://hospital-a.example/mrn|LAB-WAIT",
                        List.of("patient https://hospital-a.example/mrn|LAB-WAIT"), null), List.of());

        InboundMessage waiting = send(labResults("LAB-WAIT", "LAB-WAIT-1"), HttpStatus.ACCEPTED);
        assertThat(waiting.status()).isEqualTo(MessageStatus.WAITING);

        messages.recordSuccess(earlier, List.of());
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(lookUp(waiting.id()).status()).isEqualTo(MessageStatus.SUCCEEDED));
        assertThat(potassium("LAB-WAIT")).isEqualTo("final 5.30");
    }

    @Test
    void keepsBytesThatCannotBeDecoded() {
        // From a source of the token, so that it gets in, and not UTF-8 after the header.
        byte[] header = "MSH|^~\\&|ADT1|HOSP_A|CAREBRIDGE|CB|20261219083000||ADT^A01^ADT_A01|BYTES-1|P|2.5.1\rPID|1||"
                .getBytes(StandardCharsets.US_ASCII);
        byte[] message = Arrays.copyOf(header, header.length + 4);
        System.arraycopy(new byte[] {(byte) 0xff, 0, (byte) 0xfe, '\r'}, 0, message, header.length, 4);

        assertThat(storedPayload(send(message, HttpStatus.UNPROCESSABLE_CONTENT).id())).isEqualTo(message);
    }

    @Test
    void refusesWithoutStoringItAMessageThatNamesNoSource() {
        byte[] garbage = {(byte) 0xff, 0, (byte) 0xfe, '\n'};

        sender.post().uri("/api/messages/hl7")
                .contentType(MediaType.valueOf("application/hl7-v2"))
                .body(garbage)
                .exchange()
                .expectStatus().isForbidden();
        assertThat(jdbc.sql("select count(*) from inbound_message where payload = :payload")
                .param("payload", garbage).query(Integer.class).single()).isZero();
    }

    @Test
    void answersARepeatWithTheOutcomeOfTheFirstMessage() {
        InboundMessage first = send(admission("REPEAT-1"), HttpStatus.CREATED);

        assertThat(send(admission("REPEAT-1"), HttpStatus.CREATED)).isEqualTo(first);
        assertThat(send(admission("REPEAT-1"), HttpStatus.CREATED)).isEqualTo(first);

        assertThat(lookUp(first.id())).isEqualTo(first);
        assertThat(duplicatesOf(first.id())).isEqualTo(2);
        assertThat(attempts(first.id())).hasSize(1);
        assertThat(jdbc.sql("""
                        select outcome from processing_attempt
                        join inbound_message on id = message_id
                        where duplicate_of = :id
                        """).param("id", first.id()).query(String.class).list())
                .containsExactly("DUPLICATE", "DUPLICATE");
    }

    @Test
    void answersARepeatOfARejectedMessageWithTheSameRejection() {
        byte[] noRecordNumber = changed(admission("REPEAT-2"), "12345^^^HOSP_A^MR", "");
        InboundMessage first = send(noRecordNumber, HttpStatus.UNPROCESSABLE_CONTENT);

        assertThat(send(noRecordNumber, HttpStatus.UNPROCESSABLE_CONTENT)).isEqualTo(first);
    }

    @Test
    void rejectsAReusedControlIdWithOtherContent() {
        InboundMessage first = send(admission("REUSE-1"), HttpStatus.CREATED);
        byte[] other = changed(admission("REUSE-1"), "12345^^^HOSP_A^MR", "REUSE-OTHER^^^HOSP_A^MR");

        InboundMessage conflict = send(other, HttpStatus.CONFLICT);

        assertThat(conflict.id()).isNotEqualTo(first.id());
        assertThat(conflict.status()).isEqualTo(MessageStatus.REJECTED);
        assertThat(conflict.duplicateOf()).isEqualTo(first.id());
        assertThat(conflict.issues()).singleElement().satisfies(issue -> {
            assertThat(issue.code()).isEqualTo(MessageIssue.Code.REUSED_CONTROL_ID);
            assertThat(issue.location()).isEqualTo("MSH-10");
        });
        assertThat(lookUp(conflict.id())).isEqualTo(conflict);
        assertThat(storedPayload(conflict.id())).isEqualTo(other);
        assertThat(attempts(conflict.id())).extracting(ProcessingAttempt::outcome).containsExactly(Outcome.REJECTED);
        // The conflict must not disturb the first message, nor take its place for later repeats.
        assertThat(send(admission("REUSE-1"), HttpStatus.CREATED)).isEqualTo(first);
        http.get().uri(uri -> uri.path("/api/patients")
                        .queryParam("identifier", "https://hospital-a.example/mrn|REUSE-OTHER").build())
                .exchange().expectStatus().isOk().expectBody().json("{\"patients\": [], \"hasMore\": false}");
    }

    @Test
    void namesEveryProblemOfAReusedControlId() {
        send(admission("REUSE-2"), HttpStatus.CREATED);

        InboundMessage conflict =
                send(changed(admission("REUSE-2"), "12345^^^HOSP_A^MR", ""), HttpStatus.CONFLICT);

        assertThat(conflict.issues()).extracting(MessageIssue::location).containsExactly("PID-3", "MSH-10");
    }

    @Test
    void acceptsOnlyOneOfManySimultaneousCopies() throws Exception {
        byte[] admission = admission("RACE-1");
        Callable<InboundMessage> delivery = () -> intake.receive(admission);

        List<InboundMessage> results = new ArrayList<>();
        try (var senders = Executors.newFixedThreadPool(8)) {
            for (var result : senders.invokeAll(Collections.nCopies(24, delivery))) {
                results.add(result.get());
            }
        }

        // Every copy gets the same message back, perhaps before it is finished.
        assertThat(results).extracting(InboundMessage::id).containsOnly(results.getFirst().id());
        InboundMessage first = lookUp(results.getFirst().id());
        assertThat(first.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(duplicatesOf(first.id())).isEqualTo(23);
    }

    @Test
    void doesNotKnowAMessageThatWasNeverSent() {
        http.get().uri("/api/messages/{id}", UUID.randomUUID()).exchange().expectStatus().isNotFound();
        http.get().uri("/api/messages/{id}/attempts", UUID.randomUUID()).exchange().expectStatus().isNotFound();
    }

    /** The example admission, with its own control ID so that tests do not affect each other. */
    private static byte[] admission(String controlId) {
        return changed(fixture("adt-a01-admission.hl7"), "MSG00001", controlId);
    }

    /** The example admission for a patient and a visit of their own. */
    private static byte[] admissionOf(String patient) {
        return changed(exampleOf("adt-a01-admission.hl7", patient), "MSG00001", patient);
    }

    private static byte[] exampleOf(String fixture, String patient) {
        return changed(changed(fixture(fixture), "12345^^^", patient + "^^^"), "V9001^^^", patient + "^^^");
    }

    /** The example results for that patient. The order has the same name. */
    private static byte[] labResults(String patient, String controlId) {
        byte[] message = changed(fixture("oru-r01-electrolytes.hl7"), "LAB00001", controlId);
        message = changed(message, "L26-1001", patient);
        return changed(changed(message, "12345^^^", patient + "^^^"), "V9001^^^", patient + "^^^");
    }

    /** What the FHIR server says about the second result of the example, such as "final 5.30". */
    private static String potassium(String order) {
        Observation result = only(Observation.class, "https://hospital-a.example/lab1/result", order + "/LN/2823-3/1");
        return result.getStatus().toCode() + " " + result.getValueQuantity().getValue().toPlainString();
    }

    private static <T extends Resource> T only(Class<T> type, String system, String value) {
        Bundle found = FhirContext.forR4Cached().newRestfulGenericClient(FHIR.baseUrl()).search().forResource(type)
                .where(Patient.IDENTIFIER.exactly().systemAndCode(system, value))
                .cacheControl(new CacheControlDirective().setNoCache(true)).returnBundle(Bundle.class).execute();
        assertThat(found.getEntry()).hasSize(1);
        return type.cast(found.getEntryFirstRep().getResource());
    }

    private static byte[] fixture(String name) {
        try {
            return Files.readAllBytes(ComposeFile.REPO_ROOT.resolve("fixtures/hl7").resolve(name));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static byte[] changed(byte[] message, String from, String to) {
        String text = new String(message, StandardCharsets.US_ASCII);
        assertThat(text).contains(from);
        return text.replace(from, to).getBytes(StandardCharsets.US_ASCII);
    }

    private InboundMessage send(byte[] payload, HttpStatus expected) {
        var result = sender.post().uri("/api/messages/hl7")
                .contentType(MediaType.valueOf("application/hl7-v2"))
                .body(payload)
                .exchange()
                .expectStatus().isEqualTo(expected)
                .expectBody(InboundMessage.class)
                .returnResult();
        InboundMessage message = result.getResponseBody();
        assertThat(result.getResponseHeaders().getLocation()).hasToString("/api/messages/" + message.id());
        return message;
    }

    private InboundMessage lookUp(UUID id) {
        return http.get().uri("/api/messages/{id}", id).exchange()
                .expectStatus().isOk()
                .expectBody(InboundMessage.class).returnResult().getResponseBody();
    }

    private List<ProcessingAttempt> attempts(UUID id) {
        return List.of(http.get().uri("/api/messages/{id}/attempts", id).exchange()
                .expectStatus().isOk()
                .expectBody(ProcessingAttempt[].class).returnResult().getResponseBody());
    }

    private long lastAuditEntry() {
        return jdbc.sql("select coalesce(max(id), 0) from audit_entry").query(Long.class).single();
    }

    private int duplicatesOf(UUID id) {
        return jdbc.sql("select count(*) from inbound_message where status = 'DUPLICATE' and duplicate_of = :id")
                .param("id", id).query(Integer.class).single();
    }

    private byte[] storedPayload(UUID id) {
        return jdbc.sql("select payload from inbound_message where id = :id").param("id", id)
                .query(byte[].class).single();
    }
}
