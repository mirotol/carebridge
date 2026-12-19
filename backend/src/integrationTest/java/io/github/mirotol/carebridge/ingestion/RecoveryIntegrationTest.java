package io.github.mirotol.carebridge.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Resource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.toxiproxy.ToxiproxyContainer;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.api.CacheControlDirective;
import ca.uhn.fhir.rest.client.api.IClientInterceptor;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.client.api.IHttpRequest;
import ca.uhn.fhir.rest.client.api.IHttpResponse;
import eu.rekawek.toxiproxy.Proxy;
import eu.rekawek.toxiproxy.ToxiproxyClient;
import eu.rekawek.toxiproxy.model.ToxicDirection;
import io.github.mirotol.carebridge.ComposeFile;
import io.github.mirotol.carebridge.fhir.FhirStack;
import io.github.mirotol.carebridge.messaging.Claim;
import io.github.mirotol.carebridge.messaging.ClaimLostException;
import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageStatus;
import io.github.mirotol.carebridge.messaging.MessageStore;
import io.github.mirotol.carebridge.messaging.ProcessingAttempt;
import io.github.mirotol.carebridge.messaging.ProcessingAttempt.Outcome;

/**
 * Breaks the connection between CareBridge and a real FHIR server, and checks that every admission
 * arrives exactly once. The worker hardly ever runs by itself here: each test starts it when it is time.
 */
@SpringBootTest(webEnvironment = WebEnvironment.NONE, properties = {
        "carebridge.retry.poll-interval=1h", "carebridge.fhir.read-timeout=3s"})
class RecoveryIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Database {

        @Bean
        @ServiceConnection
        PostgreSQLContainer appDatabase() {
            return new PostgreSQLContainer(ComposeFile.image("app-db"));
        }
    }

    private static final Duration LEASE = Duration.ofMinutes(5);
    private static final int PROXY_PORT = 8666;
    private static final FhirStack FHIR = new FhirStack();
    private static final ToxiproxyContainer TOXIPROXY =
            new ToxiproxyContainer("ghcr.io/shopify/toxiproxy:2.13.0").withNetwork(FHIR.network());

    private static Proxy connection;
    /** Goes around the proxy, to see what is really on the server. */
    private static IGenericClient direct;

    @DynamicPropertySource
    static void fhirServerBehindProxy(DynamicPropertyRegistry registry) {
        registry.add("carebridge.fhir.base-url", () ->
                "http://%s:%d/fhir".formatted(TOXIPROXY.getHost(), TOXIPROXY.getMappedPort(PROXY_PORT)));
    }

    @BeforeAll
    static void start() throws IOException {
        FHIR.start();
        TOXIPROXY.start();
        connection = new ToxiproxyClient(TOXIPROXY.getHost(), TOXIPROXY.getControlPort())
                .createProxy("fhir", "0.0.0.0:" + PROXY_PORT, "fhir-server:8080");
        direct = FhirContext.forR4().newRestfulGenericClient(FHIR.baseUrl());
    }

    @AfterAll
    static void stop() {
        TOXIPROXY.stop();
        FHIR.close();
    }

    @Autowired
    private MessageIntake intake;

    @Autowired
    private RetryWorker worker;

    @Autowired
    private MessageStore messages;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private IGenericClient fhirClient;

    @Test
    void deliversAfterAnOutage() throws IOException {
        byte[] admission = admission("OUTAGE");
        connection.disable();
        InboundMessage waiting;
        try {
            waiting = intake.receive(admission);
            assertThat(waiting.status()).isEqualTo(MessageStatus.RETRY_PENDING);
            // The sender need not do anything, but it does no harm if it tries again.
            assertThat(intake.receive(admission)).isEqualTo(waiting);

            worker.processDueMessages();
            assertThat(messages.findAttempts(waiting.id())).as("not due yet").hasSize(1);

            makeDue(waiting.id());
            worker.processDueMessages();
            assertThat(messages.findAttempts(waiting.id())).hasSize(2);
        } finally {
            connection.enable();
        }

        retryUntilWritten(waiting.id());

        assertThat(messages.findAttempts(waiting.id())).extracting(ProcessingAttempt::outcome)
                .startsWith(Outcome.TEMPORARY_FAILURE, Outcome.TEMPORARY_FAILURE).endsWith(Outcome.SUCCEEDED);
        assertWrittenOnce("OUTAGE");
    }

    @Test
    void writesOnceWhenTheResponseToAWriteIsLost() throws IOException {
        var loseResponse = new LoseResponseToNextWrite();
        fhirClient.registerInterceptor(loseResponse);
        InboundMessage uncertain;
        try {
            uncertain = intake.receive(admission("LOST"));
        } finally {
            fhirClient.unregisterInterceptor(loseResponse);
            connection.toxics().get("lose-response").remove();
        }

        // CareBridge cannot know it, but the write has arrived.
        assertThat(uncertain.status()).isEqualTo(MessageStatus.RETRY_PENDING);
        assertThat(messages.findAttempts(uncertain.id())).singleElement()
                .extracting(ProcessingAttempt::reason).asString().contains("SocketTimeoutException");
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertWrittenOnce("LOST"));

        retryUntilWritten(uncertain.id());

        assertWrittenOnce("LOST");
    }

    @Test
    void leavesARunningAttemptAloneUntilItsLeaseEnds() {
        Claim running = messages.save(admission("LEASE"), LEASE);

        worker.processDueMessages();
        assertThat(messages.findAttempts(running.messageId())).hasSize(1);

        makeDue(running.messageId());
        retryUntilWritten(running.messageId());
        assertWrittenOnce("LEASE");
    }

    @Test
    void ignoresAnAttemptThatHasBeenReplaced() {
        Claim slow = messages.save(admission("SLOW"), LEASE);
        makeDue(slow.messageId());
        retryUntilWritten(slow.messageId());
        InboundMessage written = messages.find(slow.messageId()).orElseThrow();

        assertThatExceptionOfType(ClaimLostException.class)
                .isThrownBy(() -> messages.recordFailure(slow, false, "too late", List.of()));
        assertThatExceptionOfType(ClaimLostException.class)
                .isThrownBy(() -> messages.recordReading(slow, "hospital-a", "SLOW", List.of()));

        assertThat(messages.find(slow.messageId())).contains(written);
        assertThat(messages.findAttempts(slow.messageId()).getFirst().outcome()).isNull();
    }

    @Test
    void givesEachDueMessageToOneWorkerOnly() throws Exception {
        List<UUID> due = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            due.add(messages.save(new byte[] {1}, Duration.ZERO).messageId());
        }

        Callable<Optional<Claim>> claim = () -> messages.claimDue(LEASE);
        List<UUID> claimed = new ArrayList<>();
        try (var workers = Executors.newFixedThreadPool(8)) {
            for (var result : workers.invokeAll(Collections.nCopies(40, claim))) {
                result.get().map(Claim::messageId).ifPresent(claimed::add);
            }
        }

        assertThat(claimed).containsExactlyInAnyOrderElementsOf(due);
    }

    /** Lets a write reach the server, but nothing come back. */
    private static final class LoseResponseToNextWrite implements IClientInterceptor {

        @Override
        public void interceptRequest(IHttpRequest request) {
            if (request.getHttpVerbName().equals("POST")) {
                try {
                    connection.toxics().timeout("lose-response", ToxicDirection.DOWNSTREAM, 0);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        }

        @Override
        public void interceptResponse(IHttpResponse response) {
            // Nothing to do.
        }
    }

    /** More than one attempt may be needed, because connections from before the fault can still be broken. */
    private void retryUntilWritten(UUID id) {
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            makeDue(id);
            worker.processDueMessages();
            assertThat(messages.find(id).orElseThrow().status()).isEqualTo(MessageStatus.SUCCEEDED);
        });
    }

    private void makeDue(UUID id) {
        jdbc.sql("update inbound_message set due_at = now() where id = :id and due_at is not null")
                .param("id", id).update();
    }

    /** One patient and one visit that belong together, neither of them changed after it was created. */
    private static void assertWrittenOnce(String name) {
        List<Patient> patients = find(Patient.class, "https://hospital-a.example/mrn|" + name);
        List<Encounter> visits = find(Encounter.class, "https://hospital-a.example/visit|V-" + name);
        assertThat(patients).singleElement()
                .satisfies(patient -> assertThat(patient.getMeta().getVersionId()).isEqualTo("1"));
        assertThat(visits).singleElement().satisfies(visit -> {
            assertThat(visit.getMeta().getVersionId()).isEqualTo("1");
            assertThat(visit.getSubject().getReferenceElement().getIdPart())
                    .isEqualTo(patients.getFirst().getIdElement().getIdPart());
        });
    }

    private static <T extends Resource> List<T> find(Class<T> type, String identifier) {
        Bundle results = direct.search()
                .byUrl(type.getSimpleName() + "?identifier=" + identifier)
                .cacheControl(new CacheControlDirective().setNoCache(true))
                .returnBundle(Bundle.class)
                .execute();
        return results.getEntry().stream().map(entry -> type.cast(entry.getResource())).toList();
    }

    /** The example admission with its own control ID, patient and visit. */
    private static byte[] admission(String name) {
        try {
            return Files.readString(ComposeFile.REPO_ROOT.resolve("fixtures/hl7/adt-a01-admission.hl7"))
                    .replace("MSG00001", name)
                    .replace("12345^^^", name + "^^^")
                    .replace("V9001^^^", "V-" + name + "^^^")
                    .getBytes(StandardCharsets.US_ASCII);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
