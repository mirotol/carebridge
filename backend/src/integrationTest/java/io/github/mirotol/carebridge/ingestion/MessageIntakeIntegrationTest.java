package io.github.mirotol.carebridge.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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

import io.github.mirotol.carebridge.ComposeFile;
import io.github.mirotol.carebridge.fhir.AdmissionWriter;
import io.github.mirotol.carebridge.fhir.FhirServerException;
import io.github.mirotol.carebridge.fhir.FhirStack;
import io.github.mirotol.carebridge.hl7.AdmissionParser;
import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageStatus;
import io.github.mirotol.carebridge.messaging.MessageStore;
import io.github.mirotol.carebridge.messaging.ProcessingAttempt;
import io.github.mirotol.carebridge.messaging.ProcessingAttempt.Outcome;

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
    private RestTestClient http;

    @Autowired
    private MessageIntake intake;

    @Autowired
    private MessageStore messages;

    @Autowired
    private AdmissionParser parser;

    @Autowired
    private JdbcClient jdbc;

    @Test
    void savesAMessageAndLetsTheSenderLookItUp() {
        byte[] admission = admission("LOOKUP-1");

        InboundMessage accepted = send(admission, HttpStatus.CREATED);

        assertThat(accepted.status()).isEqualTo(MessageStatus.SUCCEEDED);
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

    @ParameterizedTest
    @CsvSource({"true, TEMPORARY_FAILURE", "false, PERMANENT_FAILURE"})
    void remembersWhyAnAttemptFailed(boolean temporary, Outcome expected) {
        FhirServerException problem = mock();
        when(problem.isTemporary()).thenReturn(temporary);
        when(problem.getMessage()).thenReturn("The FHIR server answered with HTTP 999");
        AdmissionWriter failingWriter = mock();
        when(failingWriter.write(any())).thenThrow(problem);

        InboundMessage failed =
                new MessageIntake(messages, parser, failingWriter).receive(admission("FAIL-" + expected));

        assertThat(failed.status()).isEqualTo(MessageStatus.FAILED);
        assertThat(attempts(failed.id())).singleElement().satisfies(attempt -> {
            assertThat(attempt.outcome()).isEqualTo(expected);
            assertThat(attempt.reason()).isEqualTo("The FHIR server answered with HTTP 999");
        });
    }

    @Test
    void leavesTheAttemptOpenWhenProcessingStopsHalfway() {
        AdmissionWriter stoppingWriter = mock();
        when(stoppingWriter.write(any())).thenThrow(new IllegalStateException("stopped"));
        byte[] admission = admission("HALFWAY-1");

        assertThatIllegalStateException().isThrownBy(
                () -> new MessageIntake(messages, parser, stoppingWriter).receive(admission));

        UUID id = jdbc.sql("select id from inbound_message where control_id = 'HALFWAY-1'")
                .query(UUID.class).single();
        assertThat(lookUp(id).status()).isEqualTo(MessageStatus.RECEIVED);
        assertThat(attempts(id)).singleElement().satisfies(attempt -> {
            assertThat(attempt.finishedAt()).isNull();
            assertThat(attempt.outcome()).isNull();
        });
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
    void keepsBytesThatCannotBeDecoded() {
        byte[] garbage = {(byte) 0xff, 0, (byte) 0xfe, '\n'};

        assertThat(storedPayload(send(garbage, HttpStatus.UNPROCESSABLE_CONTENT).id())).isEqualTo(garbage);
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
                .exchange().expectStatus().isOk().expectBody().json("[]");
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
        try {
            return Files.readString(ComposeFile.REPO_ROOT.resolve("fixtures/hl7/adt-a01-admission.hl7"))
                    .replace("MSG00001", controlId).getBytes(StandardCharsets.US_ASCII);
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
        var result = http.post().uri("/api/messages/hl7")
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

    private int duplicatesOf(UUID id) {
        return jdbc.sql("select count(*) from inbound_message where status = 'DUPLICATE' and duplicate_of = :id")
                .param("id", id).query(Integer.class).single();
    }

    private byte[] storedPayload(UUID id) {
        return jdbc.sql("select payload from inbound_message where id = :id").param("id", id)
                .query(byte[].class).single();
    }
}
