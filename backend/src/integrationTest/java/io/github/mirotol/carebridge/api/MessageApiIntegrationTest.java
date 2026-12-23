package io.github.mirotol.carebridge.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import org.hl7.fhir.r4.model.Patient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.testcontainers.postgresql.PostgreSQLContainer;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import io.github.mirotol.carebridge.ComposeFile;
import io.github.mirotol.carebridge.fhir.FhirStack;
import io.github.mirotol.carebridge.fhir.PatientSummary;
import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageCounts;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessagePage;
import io.github.mirotol.carebridge.messaging.MessageStore;
import io.github.mirotol.carebridge.messaging.QueueState;
import io.github.mirotol.carebridge.monitoring.SourceState;
import io.github.mirotol.carebridge.monitoring.SystemOverview;
import io.github.mirotol.carebridge.security.Role;
import io.github.mirotol.carebridge.security.TestLogins;
import io.github.mirotol.carebridge.security.TestSenders;

/** Browses messages over HTTP, with a real database and a real FHIR server. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "carebridge.retry.poll-interval=1h")
@AutoConfigureRestTestClient
@ExtendWith(OutputCaptureExtension.class)
class MessageApiIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Database {

        @Bean
        @ServiceConnection
        PostgreSQLContainer appDatabase() {
            return new PostgreSQLContainer(ComposeFile.image("app-db"));
        }
    }

    private static final FhirStack FHIR = new FhirStack();
    private static final String MRN_SYSTEM = "https://hospital-a.example/mrn";
    private static final String WARNING =
            "[{\"severity\": \"WARNING\", \"code\": \"UNKNOWN_CODE\", \"location\": \"PID-8\", \"description\": \"x\"}]";
    private static final String ERROR =
            "[{\"severity\": \"ERROR\", \"code\": \"MISSING_VALUE\", \"location\": \"PID-3\", \"description\": \"x\"}]";
    private static final Instant NOON = Instant.parse("2026-12-19T12:00:00.123456Z");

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
    private JdbcClient jdbc;

    @Autowired
    private MessageStore messages;

    @Autowired
    private IGenericClient fhir;

    @BeforeEach
    void logIn() {
        http = TestLogins.as(Role.SUPERVISOR, server, jdbc);
        sender = TestSenders.sender(server, jdbc);
    }

    @BeforeEach
    void forgetTheMessagesOfOtherTests() {
        jdbc.sql("delete from processing_attempt").update();
        jdbc.sql("delete from inbound_message").update();
    }

    @Test
    void listsNothingBeforeTheFirstMessage() {
        assertThat(list("")).isEqualTo(new MessagePage(List.of(), null));
    }

    @Test
    void pagesThroughTheMessagesWhileNewOnesArrive() {
        List<UUID> newestFirst = IntStream.range(0, 5)
                .mapToObj(age -> store("SUCCEEDED", NOON.minusSeconds(age), "[]")).toList();

        MessagePage first = list("?size=2");
        store("SUCCEEDED", NOON.plusSeconds(1), "[]");
        MessagePage second = list("?size=2&cursor=" + first.nextCursor());
        store("SUCCEEDED", NOON.plusSeconds(2), "[]");
        MessagePage third = list("?size=2&cursor=" + second.nextCursor());

        assertThat(ids(first)).isEqualTo(newestFirst.subList(0, 2));
        assertThat(ids(second)).isEqualTo(newestFirst.subList(2, 4));
        assertThat(ids(third)).isEqualTo(newestFirst.subList(4, 5));
        assertThat(third.nextCursor()).isNull();
        assertThat(list("").messages()).hasSize(7);
    }

    @Test
    void offersNoNextPageAfterAFullLastOne() {
        store("SUCCEEDED", NOON, "[]");
        store("SUCCEEDED", NOON.minusSeconds(1), "[]");

        assertThat(list("?size=2").messages()).hasSize(2);
        assertThat(list("?size=2").nextCursor()).isNull();
    }

    @Test
    void neitherRepeatsNorSkipsMessagesOfTheSameMoment() {
        List<UUID> stored = IntStream.range(0, 7).mapToObj(i -> store("SUCCEEDED", NOON, "[]")).toList();

        var seen = new ArrayList<UUID>();
        String cursor = null;
        do {
            MessagePage page = list("?size=2" + (cursor == null ? "" : "&cursor=" + cursor));
            seen.addAll(ids(page));
            cursor = page.nextCursor();
        } while (cursor != null);

        assertThat(seen).containsExactlyInAnyOrderElementsOf(stored);
        assertThat(ids(list(""))).isEqualTo(seen);
    }

    @Test
    void filtersByStatusAndWarnings() {
        UUID fine = store("SUCCEEDED", NOON, "[]");
        UUID doubtful = store("SUCCEEDED", NOON.minusSeconds(1), WARNING);
        UUID rejected = store("REJECTED", NOON.minusSeconds(2), ERROR);
        UUID failed = store("FAILED", NOON.minusSeconds(3), "[]");
        UUID failedWithWarning = store("FAILED", NOON.minusSeconds(4), ERROR.replace("]", ", ") + WARNING.substring(1));

        assertThat(ids(list(""))).containsExactly(fine, doubtful, rejected, failed, failedWithWarning);
        assertThat(ids(list("?status=SUCCEEDED"))).containsExactly(fine, doubtful);
        assertThat(ids(list("?status=WAITING"))).isEmpty();
        assertThat(ids(list("?status=FAILED,REJECTED"))).containsExactly(rejected, failed, failedWithWarning);
        assertThat(ids(list("?withWarnings=true"))).containsExactly(doubtful, failedWithWarning);
        assertThat(ids(list("?withWarnings=true&status=FAILED"))).containsExactly(failedWithWarning);
        MessagePage page = list("?status=FAILED,REJECTED&size=1");
        assertThat(ids(page)).containsExactly(rejected);
        assertThat(ids(list("?status=FAILED,REJECTED&cursor=" + page.nextCursor())))
                .containsExactly(failed, failedWithWarning);
    }

    @Test
    void filtersBySource() {
        UUID hospital = store("SUCCEEDED", NOON, "[]");
        UUID failed = store("FAILED", NOON.minusSeconds(1), "[]");
        UUID laboratory = store("FAILED", NOON.minusSeconds(2), "[]");
        UUID stranger = store("REJECTED", NOON.minusSeconds(3), ERROR);
        comesFrom("hospital-a", hospital, failed);
        comesFrom("hospital-a-lab", laboratory);
        // Not read yet, so it could still turn out to be from anybody.
        messages.save(new byte[] {1}, Duration.ofMinutes(1));

        assertThat(ids(list("?source=hospital-a"))).containsExactly(hospital, failed);
        assertThat(ids(list("?source=hospital-a&status=FAILED"))).containsExactly(failed);
        assertThat(ids(list("?source=nobody"))).isEmpty();
        assertThat(ids(list("?unknownSource=true"))).containsExactly(stranger);
        assertThat(list("?source=").messages()).hasSize(5);
        MessagePage page = list("?source=hospital-a&size=1");
        assertThat(ids(list("?source=hospital-a&cursor=" + page.nextCursor()))).containsExactly(failed);
    }

    private void comesFrom(String source, UUID... stored) {
        jdbc.sql("update inbound_message set source = :source where id in (:ids)")
                .param("source", source).param("ids", List.of(stored)).update();
    }

    @Test
    void showsTheOriginalInItsOwnCharacterSetAndNowhereElse(CapturedOutput output) {
        String original = admission("ORIGINAL-1", "original-1", "Z\u00fcrcher")
                .replace("|2.5.1", "|2.5.1||||||8859/1");
        InboundMessage message = send(original, StandardCharsets.ISO_8859_1, HttpStatus.CREATED);

        assertThat(payload(message.id())).isEqualTo(original);
        for (String path : List.of("", "/" + message.id(), "/" + message.id() + "/attempts")) {
            assertThat(get("/api/messages" + path)).doesNotContain("Z\u00fcrcher", "original-1", MRN_SYSTEM);
        }
        assertThat(output).doesNotContain("Z\u00fcrcher", "original-1", MRN_SYSTEM);
    }

    @Test
    void showsMessagesThatCannotBeRead() {
        // Over HTTP, a message without a header names no source, so no sender token may send it and it is never
        // stored. Over MLLP it still is, and the operator has to be able to see it.
        UUID noHeader = messages.save("PID|1||Z\u00fcrcher".getBytes(StandardCharsets.UTF_8), Duration.ofMinutes(1))
                .messageId();
        String unknownSet = admission("ORIGINAL-2", "original-2", "Example").replace("|2.5.1", "|2.5.1||||||KLINGON");
        InboundMessage unknown = send(unknownSet, StandardCharsets.US_ASCII, HttpStatus.UNPROCESSABLE_CONTENT);

        assertThat(payload(noHeader)).isEqualTo("PID|1||Z\u00fcrcher");
        assertThat(payload(unknown.id())).isEqualTo(unknownSet);
        assertThat(patients(noHeader)).isEmpty();
    }

    @Test
    void findsThePatientAMessageWasWrittenTo() {
        InboundMessage message = send(admission("PATIENT-1", "patient-1", "Example"), StandardCharsets.US_ASCII,
                HttpStatus.CREATED);

        assertThat(patients(message.id())).singleElement().satisfies(patient ->
                assertThat(patient.medicalRecordNumbers().getFirst().value()).isEqualTo("patient-1"));
    }

    @Test
    void findsBothPatientsWhoShareARecordNumber() {
        String one = createPatient("shared-1");
        String other = createPatient("shared-1");

        InboundMessage message = send(admission("SHARED-1", "shared-1", "Example"), StandardCharsets.US_ASCII,
                HttpStatus.UNPROCESSABLE_CONTENT);

        assertThat(message.issues()).extracting(MessageIssue::code)
                .containsExactly(MessageIssue.Code.AMBIGUOUS_PATIENT);
        assertThat(patients(message.id())).extracting(PatientSummary::resourceId).containsExactlyInAnyOrder(one, other);
    }

    /** HAPI would otherwise answer the second search with the result of the first one. */
    @Test
    void findsAPatientWhoWasCreatedAMomentAgo() {
        UUID id = store("FAILED", NOON, "[]");
        jdbc.sql("""
                        update inbound_message set patient_key = :key, patient_order = 1, writes = array['admission']
                        where id = :id
                        """)
                .param("key", MRN_SYSTEM + "|late-1").param("id", id).update();
        assertThat(patients(id)).isEmpty();

        String created = createPatient("late-1");

        assertThat(patients(id)).extracting(PatientSummary::resourceId).containsExactly(created);
    }

    /** The whole way: a sender's message, the settings, the database and the answer for an operator. */
    @Test
    void showsAnOperatorWhetherEverythingWorks() {
        send(admission("OVERVIEW-1", "overview-1", "Koskinen"), StandardCharsets.US_ASCII, HttpStatus.CREATED);
        RestTestClient operator = TestLogins.as(Role.OPERATOR, server, jdbc);

        SystemOverview overview = overview(operator);
        assertThat(overview.sources()).extracting(SourceState::name).containsExactly("hospital-a", "hospital-a-lab");
        SourceState hospital = overview.sources().getFirst();
        assertThat(hospital.silent()).isFalse();
        assertThat(hospital.lastDay()).isEqualTo(new MessageCounts(1, 0, 0, 0, 0));
        assertThat(overview.sources().getLast().lastReceivedAt()).isNull();
        assertThat(overview.queue()).isEqualTo(new QueueState(0, 0, 0, 0, null));

        jdbc.sql("update inbound_message set received_at = received_at - interval '5 hours'").update();

        assertThat(overview(operator).sources()).extracting(SourceState::silent).containsExactly(true, false);
        assertThat(get("/api/overview")).doesNotContain("overview-1", "OVERVIEW-1", "Koskinen", MRN_SYSTEM);
    }

    private static SystemOverview overview(RestTestClient operator) {
        return operator.get().uri("/api/overview").exchange()
                .expectStatus().isOk()
                .expectBody(SystemOverview.class).returnResult().getResponseBody();
    }

    /** Puts a finished message straight into the database, where its time and status can be chosen. */
    private UUID store(String status, Instant receivedAt, String issues) {
        return jdbc.sql("""
                        insert into inbound_message (payload, status, received_at, issues)
                        values ('x', :status, :receivedAt, cast(:issues as jsonb))
                        returning id
                        """)
                .param("status", status)
                .param("receivedAt", receivedAt.atOffset(ZoneOffset.UTC))
                .param("issues", issues)
                .query(UUID.class).single();
    }

    private String createPatient(String recordNumber) {
        var patient = new Patient();
        patient.addIdentifier().setSystem(MRN_SYSTEM).setValue(recordNumber);
        return fhir.create().resource(patient).execute().getId().getIdPart();
    }

    /** The example admission, changed so that the tests do not affect each other. */
    private static String admission(String controlId, String recordNumber, String familyName) {
        try {
            return Files.readString(ComposeFile.REPO_ROOT.resolve("fixtures/hl7/adt-a01-admission.hl7"))
                    .replace("MSG00001", controlId)
                    .replace("12345^", recordNumber + "^")
                    .replace("V9001^", "V-" + recordNumber + "^")
                    .replace("Example^", familyName + "^");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private InboundMessage send(String message, Charset characterSet, HttpStatus expected) {
        return sender.post().uri("/api/messages/hl7")
                .contentType(MediaType.valueOf("application/hl7-v2"))
                .body(message.getBytes(characterSet))
                .exchange()
                .expectStatus().isEqualTo(expected)
                .expectBody(InboundMessage.class).returnResult().getResponseBody();
    }

    private MessagePage list(String query) {
        return http.get().uri("/api/messages" + query).exchange()
                .expectStatus().isOk()
                .expectBody(MessagePage.class).returnResult().getResponseBody();
    }

    private static List<UUID> ids(MessagePage page) {
        return page.messages().stream().map(InboundMessage::id).toList();
    }

    private String payload(UUID id) {
        return new String(http.get().uri("/api/messages/{id}/payload", id).exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("Cache-Control", "no-store")
                .expectBody().returnResult().getResponseBodyContent(), StandardCharsets.UTF_8);
    }

    private List<PatientSummary> patients(UUID id) {
        return List.of(http.get().uri("/api/messages/{id}/patients", id).exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("Cache-Control", "no-store")
                .expectBody(PatientSummary[].class).returnResult().getResponseBody());
    }

    private String get(String uri) {
        return http.get().uri(uri).exchange()
                .expectStatus().isOk()
                .expectBody(String.class).returnResult().getResponseBody();
    }
}
