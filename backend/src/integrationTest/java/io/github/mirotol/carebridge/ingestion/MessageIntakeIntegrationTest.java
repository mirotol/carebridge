package io.github.mirotol.carebridge.ingestion;

import static org.assertj.core.api.Assertions.assertThat;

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
import io.github.mirotol.carebridge.fhir.FhirStack;
import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageStatus;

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
    }

    @Test
    void keepsARejectedMessageAndTheReasons() {
        byte[] noRecordNumber = new String(admission("REJECT-1"), StandardCharsets.US_ASCII)
                .replace("12345^^^HOSP_A^MR", "").getBytes(StandardCharsets.US_ASCII);

        InboundMessage rejected = send(noRecordNumber, HttpStatus.UNPROCESSABLE_CONTENT);

        assertThat(rejected.status()).isEqualTo(MessageStatus.REJECTED);
        assertThat(rejected.issues()).singleElement()
                .extracting(MessageIssue::location).isEqualTo("PID-3");
        assertThat(lookUp(rejected.id())).isEqualTo(rejected);
        assertThat(storedPayload(rejected.id())).isEqualTo(noRecordNumber);
    }

    @Test
    void keepsBytesThatCannotBeDecoded() {
        byte[] garbage = {(byte) 0xff, 0, (byte) 0xfe, '\n'};

        assertThat(storedPayload(send(garbage, HttpStatus.UNPROCESSABLE_CONTENT).id())).isEqualTo(garbage);
    }

    @Test
    void pointsARepeatedControlIdToTheFirstMessage() {
        InboundMessage first = send(admission("REPEAT-1"), HttpStatus.CREATED);

        InboundMessage second = send(admission("REPEAT-1"), HttpStatus.CONFLICT);
        InboundMessage third = send(admission("REPEAT-1"), HttpStatus.CONFLICT);

        assertThat(second.duplicateOf()).isEqualTo(first.id());
        assertThat(third.duplicateOf()).isEqualTo(first.id());
        assertThat(lookUp(first.id())).isEqualTo(first);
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

        assertThat(results).filteredOn(message -> message.status() == MessageStatus.SUCCEEDED).hasSize(1);
        assertThat(results).filteredOn(message -> message.status() == MessageStatus.DUPLICATE).hasSize(23);
    }

    @Test
    void doesNotKnowAMessageThatWasNeverSent() {
        http.get().uri("/api/messages/{id}", UUID.randomUUID()).exchange().expectStatus().isNotFound();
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

    private byte[] storedPayload(UUID id) {
        return jdbc.sql("select payload from inbound_message where id = :id").param("id", id)
                .query(byte[].class).single();
    }
}
