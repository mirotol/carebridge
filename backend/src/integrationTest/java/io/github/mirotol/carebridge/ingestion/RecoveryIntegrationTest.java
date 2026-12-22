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
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.DiagnosticReport.DiagnosticReportStatus;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Observation.ObservationStatus;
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
import io.github.mirotol.carebridge.fhir.FhirRequests;
import io.github.mirotol.carebridge.fhir.FhirStack;
import io.github.mirotol.carebridge.messaging.Claim;
import io.github.mirotol.carebridge.messaging.ClaimLostException;
import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageStatus;
import io.github.mirotol.carebridge.messaging.MessageStore;
import io.github.mirotol.carebridge.messaging.MessageType;
import io.github.mirotol.carebridge.messaging.PatientWrites;
import io.github.mirotol.carebridge.messaging.ProcessingAttempt;
import io.github.mirotol.carebridge.messaging.ProcessingAttempt.Outcome;
import io.github.mirotol.carebridge.messaging.RestartRefusedException;

/**
 * Breaks the connection between CareBridge and a real FHIR server, and checks that every message
 * arrives exactly once and in order. The worker hardly ever runs by itself here: each test starts it when it is time.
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
        InboundMessage uncertain = receiveAndLoseTheResponse(admission("LOST"));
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
                .isThrownBy(() -> messages.recordReading(
                        slow, MessageType.ADMISSION, "hospital-a", "SLOW",
                        new PatientWrites("patient", List.of("patient patient"), null), List.of()));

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

    @Test
    void keepsTheNewestNameWhenAnOlderMessageIsRetried() throws IOException {
        InboundMessage older = receiveDuringOutage(admission("ORDER", "ORDER-1", "Maiden"));
        InboundMessage newer = intake.receive(admission("ORDER", "ORDER-2", "Married"));
        assertThat(newer.status()).isEqualTo(MessageStatus.WAITING);
        // Nobody else has to wait.
        assertThat(intake.receive(admission("BYSTANDER")).status()).isEqualTo(MessageStatus.SUCCEEDED);
        worker.processDueMessages();
        assertThat(messages.findAttempts(newer.id())).as("no pointless attempts").hasSize(1);

        retryUntilWritten(older.id());
        worker.processDueMessages();

        assertThat(messages.find(newer.id()).orElseThrow().status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(messages.findAttempts(newer.id())).extracting(ProcessingAttempt::outcome)
                .containsExactly(Outcome.POSTPONED, Outcome.SUCCEEDED);
        assertThat(familyNameOf("ORDER")).isEqualTo("Married");
        assertThat(find(Encounter.class, "https://hospital-a.example/visit|V-ORDER-1")).hasSize(1);
        assertThat(find(Encounter.class, "https://hospital-a.example/visit|V-ORDER-2")).hasSize(1);
    }

    @Test
    void stopsWaitingWhenTheOlderMessageIsGivenUpAndNeverUndoesTheNewerOne() throws IOException {
        InboundMessage older = receiveDuringOutage(admissionAt("0900", "GIVEUP", "GIVEUP-1", "V-GIVEUP", "Maiden"));
        InboundMessage newer = intake.receive(admissionAt("1000", "GIVEUP", "GIVEUP-2", "V-GIVEUP", "Married"));
        assertThat(newer.status()).isEqualTo(MessageStatus.WAITING);

        giveUp(older.id());
        retryUntilWritten(newer.id());

        assertThatExceptionOfType(RestartRefusedException.class).isThrownBy(() -> intake.retry(older.id()))
                .withMessageStartingWith("A newer message");
        assertThat(messages.find(older.id()).orElseThrow().status()).isEqualTo(MessageStatus.FAILED);
        assertThat(familyNameOf("GIVEUP")).isEqualTo("Married");
    }

    @Test
    void refusesToRestartWhileANewerMessageIsBeingWritten() throws IOException {
        InboundMessage older = receiveDuringOutage(admission("BUSY", "BUSY-1", "Maiden"));
        giveUp(older.id());
        Claim newer = messages.save(admission("BUSY", "BUSY-2", "Married"), LEASE);
        messages.recordReading(
                newer, MessageType.ADMISSION, "hospital-a", "BUSY-2",
                new PatientWrites("https://hospital-a.example/mrn|BUSY",
                        // What MessageProcessor says that an admission writes, apart from the visit.
                        List.of("patient https://hospital-a.example/mrn|BUSY"), null), List.of());

        assertThatExceptionOfType(RestartRefusedException.class).isThrownBy(() -> intake.retry(older.id()));

        // The newer one has failed in the meantime, so there is nothing left to undo.
        messages.recordFailure(newer, false, "test", List.of());
        assertThat(intake.retry(older.id()).orElseThrow().status()).isEqualTo(MessageStatus.SUCCEEDED);
    }

    @Test
    void restartsAMessageThatWasGivenUp() throws IOException {
        InboundMessage failed = receiveDuringOutage(admission("RESTART"));
        giveUp(failed.id());
        int attempts = messages.findAttempts(failed.id()).size();

        assertThat(intake.retry(failed.id()).orElseThrow().status()).isEqualTo(MessageStatus.SUCCEEDED);

        assertThat(messages.findAttempts(failed.id())).hasSize(attempts + 1);
        assertWrittenOnce("RESTART");
        assertThatExceptionOfType(RestartRefusedException.class).isThrownBy(() -> intake.retry(failed.id()))
                .withMessageStartingWith("Only a message");
        assertThat(intake.retry(UUID.randomUUID())).isEmpty();
    }

    @Test
    void usesOnlyTheVisitOfAMessageThatWasOvertakenBeforeItWasRead() {
        // The attempt died before it knew the patient, so the newer message could not wait for it.
        UUID older = messages.save(admission("UNREAD", "UNREAD-1", "Maiden"), LEASE).messageId();
        assertThat(intake.receive(admission("UNREAD", "UNREAD-2", "Married")).status())
                .isEqualTo(MessageStatus.SUCCEEDED);

        makeDue(older);
        worker.processDueMessages();

        // Both were recorded at the same time, so the order of arrival decides.
        assertOnlyTheVisitWasUsed(messages.find(older).orElseThrow());
        assertThat(familyNameOf("UNREAD")).isEqualTo("Married");
        assertThat(visit("V-UNREAD-1").getSubject().getReference())
                .isEqualTo(visit("V-UNREAD-2").getSubject().getReference());
    }

    @Test
    void usesAMessageThatWasReadLateIfItWasRecordedLast() {
        UUID newer = messages.save(
                admissionAt("1000", "LATEREAD", "LATEREAD-1", "V-LATEREAD", "Married"), LEASE).messageId();
        intake.receive(admissionAt("0900", "LATEREAD", "LATEREAD-2", "V-LATEREAD", "Maiden"));

        makeDue(newer);
        worker.processDueMessages();

        InboundMessage read = messages.find(newer).orElseThrow();
        assertThat(read.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(read.issues()).isEmpty();
        assertThat(familyNameOf("LATEREAD")).isEqualTo("Married");
    }

    /** The example in ADR 18. */
    @Test
    void usesTheVisitOfALateAdmissionButNotTheOldName() {
        intake.receive(admissionAt("1000", "LATE", "LATE-2", "V-LATE-2", "Married"));

        InboundMessage late = intake.receive(admissionAt("0900", "LATE", "LATE-1", "V-LATE-1", "Maiden"));

        assertOnlyTheVisitWasUsed(late);
        assertThat(late.issues().toString()).doesNotContain("Maiden", "Married", "LATE");
        assertThat(familyNameOf("LATE")).isEqualTo("Married");
        assertThat(visit("V-LATE-1").getSubject().getReference())
                .isEqualTo(visit("V-LATE-2").getSubject().getReference());
    }

    @Test
    void changesNothingIfTheVisitOfALateAdmissionIsOutdatedToo() {
        intake.receive(admissionAt("1000", "UNDO", "UNDO-2", "V-UNDO", "Married"));
        byte[] emergency = text(admissionAt("0900", "UNDO", "UNDO-1", "V-UNDO", "Maiden"))
                .replace("PV1|1|I|", "PV1|1|E|").getBytes(StandardCharsets.US_ASCII);

        InboundMessage late = intake.receive(emergency);

        assertThat(late.status()).as("nobody has to do anything").isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(late.issues()).extracting(MessageIssue::location).containsExactly("PID", "PV1");
        assertThat(familyNameOf("UNDO")).isEqualTo("Married");
        assertThat(visit("V-UNDO").getClass_().getCode()).isEqualTo("IMP");
        assertThat(visit("V-UNDO").getMeta().getVersionId()).isEqualTo("1");
    }

    @Test
    void usesTheLastOfTwoMessagesThatWereRecordedInTheSameMinute() {
        intake.receive(admissionAt("1000", "EQUAL", "EQUAL-1", "V-EQUAL", "Maiden"));
        InboundMessage second = intake.receive(admissionAt("1000", "EQUAL", "EQUAL-2", "V-EQUAL", "Married"));

        assertThat(second.issues()).isEmpty();
        assertThat(familyNameOf("EQUAL")).isEqualTo("Married");
    }

    /** The laboratory system stands for any second system, whose clock nobody has compared with the first. */
    @Test
    void goesByTheOrderOfArrivalBetweenTwoSources() {
        intake.receive(admissionAt("1000", "CLOCKS", "CLOCKS-1", "V-CLOCKS", "Maiden"));
        InboundMessage other = intake.receive(text(
                admissionAt("0900", "CLOCKS", "CLOCKS-2", "V-CLOCKS", "Married"))
                .replace("|ADT1|", "|LAB1|").getBytes(StandardCharsets.US_ASCII));

        assertThat(other.source()).isEqualTo("hospital-a-lab");
        assertThat(other.issues()).isEmpty();
        assertThat(familyNameOf("CLOCKS")).isEqualTo("Married");
    }

    /** If it counted, every correct message until that day would look old. */
    @Test
    void doesNotLetAClockInTheFutureBlockLaterMessages() {
        InboundMessage wrong = intake.receive(text(admissionAt("1000", "FUTURE", "FUTURE-1", "V-FUTURE", "Maiden"))
                .replace("EVN||2026", "EVN||2099").getBytes(StandardCharsets.US_ASCII));
        assertThat(wrong.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(wrong.issues()).extracting(MessageIssue::location).containsExactly("EVN-2");

        assertThat(intake.receive(admissionAt("1001", "FUTURE", "FUTURE-2", "V-FUTURE", "Married")).issues()).isEmpty();
        assertThat(familyNameOf("FUTURE")).isEqualTo("Married");
    }

    @Test
    void usesAnAdmissionThatDoesNotSayWhenItWasRecorded() {
        intake.receive(admissionAt("1000", "NOTIME", "NOTIME-1", "V-NOTIME", "Maiden"));
        InboundMessage second = intake.receive(text(
                admissionAt("0900", "NOTIME", "NOTIME-2", "V-NOTIME", "Married"))
                .replaceFirst("EVN[^\r]*\r", "").getBytes(StandardCharsets.US_ASCII));

        assertThat(second.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(second.issues()).extracting(MessageIssue::code).containsExactly(MessageIssue.Code.MISSING_VALUE);
        assertThat(familyNameOf("NOTIME")).isEqualTo("Married");
    }

    /** An outdated message can still have the wrong record number. */
    @Test
    void rejectsALateAdmissionWithAnotherBirthDate() {
        intake.receive(admissionAt("1000", "BIRTH", "BIRTH-2", "V-BIRTH-2", "Married"));

        InboundMessage late = intake.receive(text(admissionAt("0900", "BIRTH", "BIRTH-1", "V-BIRTH-1", "Other"))
                .replace("19700517", "19800101").getBytes(StandardCharsets.US_ASCII));

        assertThat(late.status()).isEqualTo(MessageStatus.REJECTED);
        assertThat(late.issues().getLast().location()).isEqualTo("PID-7");
        assertThat(find(Encounter.class, "https://hospital-a.example/visit|V-BIRTH-1")).isEmpty();
    }

    @Test
    void decidesAgainAfterAnOutage() throws IOException {
        InboundMessage newer = receiveDuringOutage(admissionAt("1000", "AGAIN", "AGAIN-2", "V-AGAIN-2", "Married"));
        InboundMessage late = intake.receive(admissionAt("0900", "AGAIN", "AGAIN-1", "V-AGAIN-1", "Maiden"));
        assertThat(late.status()).isEqualTo(MessageStatus.WAITING);

        retryUntilWritten(newer.id());
        worker.processDueMessages();

        assertOnlyTheVisitWasUsed(messages.find(late.id()).orElseThrow());
        assertThat(familyNameOf("AGAIN")).isEqualTo("Married");
    }

    @Test
    void restartsAnAdmissionForItsVisitAfterNewerDataForThePatient() throws IOException {
        InboundMessage older = receiveDuringOutage(
                admissionAt("0900", "VISITONLY", "VISITONLY-1", "V-VISITONLY-1", "Maiden"));
        giveUp(older.id());
        intake.receive(admissionAt("1000", "VISITONLY", "VISITONLY-2", "V-VISITONLY-2", "Married"));

        assertOnlyTheVisitWasUsed(intake.retry(older.id()).orElseThrow());

        assertThat(familyNameOf("VISITONLY")).isEqualTo("Married");
        assertThat(visit("V-VISITONLY-1").getSubject().getReference())
                .isEqualTo(visit("V-VISITONLY-2").getSubject().getReference());
    }

    @Test
    void restartsAMessageThatWasRecordedLastAlthoughAnotherArrivedAfterIt() throws IOException {
        InboundMessage newer = receiveDuringOutage(admissionAt("1000", "NEWEST", "NEWEST-2", "V-NEWEST", "Married"));
        giveUp(newer.id());
        intake.receive(admissionAt("0900", "NEWEST", "NEWEST-1", "V-NEWEST", "Maiden"));

        InboundMessage restarted = intake.retry(newer.id()).orElseThrow();

        assertThat(restarted.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(restarted.issues()).isEmpty();
        assertThat(familyNameOf("NEWEST")).isEqualTo("Married");
    }

    @Test
    void doesNotReopenAVisitWithALateAdmission() {
        intake.receive(dischargeAt("1000", "ENDED", "ENDED-2", "V-ENDED", "Example"));

        InboundMessage late = intake.receive(admissionAt("0900", "ENDED", "ENDED-1", "V-ENDED", "Example"));

        assertThat(late.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(late.issues()).extracting(MessageIssue::location).containsExactly("PID", "PV1");
        assertEnded("V-ENDED");
        assertThat(visit("V-ENDED").getMeta().getVersionId()).isEqualTo("1");
    }

    /** The update says nothing about the end, so the same two messages give the same result in either order. */
    @Test
    void endsTheVisitWhetherTheDischargeArrivesBeforeOrAfterANewerUpdate() {
        intake.receive(admissionAt("0800", "INORDER", "INORDER-1", "V-INORDER", "Maiden"));
        intake.receive(dischargeAt("0900", "INORDER", "INORDER-2", "V-INORDER", "Maiden"));
        intake.receive(updateAt("1000", "INORDER", "INORDER-3", "V-INORDER", "Married"));

        intake.receive(admissionAt("0800", "LATEEND", "LATEEND-1", "V-LATEEND", "Maiden"));
        intake.receive(updateAt("1000", "LATEEND", "LATEEND-3", "V-LATEEND", "Married"));
        InboundMessage late = intake.receive(dischargeAt("0900", "LATEEND", "LATEEND-2", "V-LATEEND", "Maiden"));

        assertThat(late.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(late.issues()).extracting(MessageIssue::location).containsExactly("PID", "PV1");
        for (String name : List.of("INORDER", "LATEEND")) {
            assertThat(familyNameOf(name)).isEqualTo("Married");
            assertEnded("V-" + name);
        }
    }

    @Test
    void keepsAVisitOpenThatANewerUpdateHasReopened() {
        intake.receive(admissionAt("0800", "REOPENED", "REOPENED-1", "V-REOPENED", "Maiden"));
        intake.receive(withoutEnd(updateAt("1000", "REOPENED", "REOPENED-3", "V-REOPENED", "Married")));

        InboundMessage late = intake.receive(dischargeAt("0900", "REOPENED", "REOPENED-2", "V-REOPENED", "Maiden"));

        assertThat(late.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(late.issues()).extracting(MessageIssue::location).containsExactly("PID", "PV1", "PV1-45");
        assertThat(visit("V-REOPENED").getStatus()).isEqualTo(Encounter.EncounterStatus.INPROGRESS);
        assertThat(visit("V-REOPENED").getPeriod().hasEnd()).isFalse();
    }

    @Test
    void opensAVisitAgainWhenItsDischargeIsCancelled() {
        intake.receive(admissionAt("0800", "CANCEL", "CANCEL-1", "V-CANCEL", "Example"));
        intake.receive(dischargeAt("0900", "CANCEL", "CANCEL-2", "V-CANCEL", "Example"));
        assertEnded("V-CANCEL");

        InboundMessage cancelled =
                intake.receive(cancelledDischargeAt("1000", "CANCEL", "CANCEL-3", "V-CANCEL", "Example"));

        assertThat(cancelled.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(cancelled.issues()).isEmpty();
        assertOpen("V-CANCEL");
    }

    @Test
    void doesNotEndAVisitWithALateDischargeThatWasCancelled() {
        intake.receive(admissionAt("0800", "LATEA03", "LATEA03-1", "V-LATEA03", "Example"));
        intake.receive(cancelledDischargeAt("1000", "LATEA03", "LATEA03-3", "V-LATEA03", "Example"));

        InboundMessage late = intake.receive(dischargeAt("0900", "LATEA03", "LATEA03-2", "V-LATEA03", "Example"));

        assertThat(late.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(late.issues()).extracting(MessageIssue::location).containsExactly("PID", "PV1", "PV1-45");
        assertOpen("V-LATEA03");
    }

    /** The patient was discharged again after the first discharge had been cancelled. */
    @Test
    void doesNotReopenAVisitWithALateCancellationOfAnEarlierDischarge() {
        intake.receive(admissionAt("0800", "LATEA13", "LATEA13-1", "V-LATEA13", "Example"));
        intake.receive(dischargeAt("1100", "LATEA13", "LATEA13-3", "V-LATEA13", "Example"));

        InboundMessage late =
                intake.receive(cancelledDischargeAt("1000", "LATEA13", "LATEA13-2", "V-LATEA13", "Example"));

        assertThat(late.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(late.issues()).extracting(MessageIssue::location).containsExactly("PID", "PV1", "PV1-45");
        assertEnded("V-LATEA13");
    }

    /** The update says nothing about the end, so it does not stand in the way of the cancellation. */
    @Test
    void reopensAVisitWithACancellationThatArrivesAfterANewerUpdate() {
        intake.receive(dischargeAt("0900", "BEHIND", "BEHIND-1", "V-BEHIND", "Maiden"));
        intake.receive(updateAt("1100", "BEHIND", "BEHIND-3", "V-BEHIND", "Married"));
        assertEnded("V-BEHIND");

        InboundMessage late = intake.receive(cancelledDischargeAt("1000", "BEHIND", "BEHIND-2", "V-BEHIND", "Maiden"));

        assertThat(late.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(late.issues()).extracting(MessageIssue::location).containsExactly("PID", "PV1");
        assertThat(familyNameOf("BEHIND")).isEqualTo("Married");
        assertOpen("V-BEHIND");
    }

    /** The update has written the visit, but only an admission or its cancellation says whether it takes place. */
    @Test
    void cancelsAVisitThoughANewerUpdateArrivedFirst() {
        intake.receive(admissionAt("0800", "A11LATE", "A11LATE-1", "V-A11LATE", "Maiden"));
        intake.receive(updateAt("1000", "A11LATE", "A11LATE-3", "V-A11LATE", "Married"));

        InboundMessage late =
                intake.receive(cancelledAdmissionAt("0900", "A11LATE", "A11LATE-2", "V-A11LATE", "Maiden"));

        assertThat(late.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(late.issues()).extracting(MessageIssue::location).containsExactly("PID", "PV1");
        assertThat(familyNameOf("A11LATE")).isEqualTo("Married");
        assertCancelled("V-A11LATE");
    }

    @Test
    void doesNotCancelAVisitThatANewerAdmissionHasBroughtBack() {
        intake.receive(admissionAt("1000", "A11OLD", "A11OLD-2", "V-A11OLD", "Example"));

        InboundMessage late = intake.receive(cancelledAdmissionAt("0900", "A11OLD", "A11OLD-1", "V-A11OLD", "Example"));

        assertThat(late.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(late.issues()).extracting(MessageIssue::location).containsExactly("PID", "PV1", "EVN");
        assertOpen("V-A11OLD");
    }

    /** Neither the admission nor the discharge is newer than the cancellation, so nobody has to do anything. */
    @Test
    void keepsAVisitCancelledWhateverIsOlderOrDoesNotSayOtherwise() {
        InboundMessage first =
                intake.receive(cancelledAdmissionAt("1000", "A11FIRST", "A11FIRST-3", "V-A11FIRST", "Example"));
        assertThat(first.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(first.issues()).isEmpty();
        assertCancelled("V-A11FIRST");

        InboundMessage admission =
                intake.receive(admissionAt("0800", "A11FIRST", "A11FIRST-1", "V-A11FIRST", "Example"));
        assertThat(admission.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(admission.issues()).extracting(MessageIssue::location).containsExactly("PID", "PV1");
        InboundMessage discharge =
                intake.receive(dischargeAt("0900", "A11FIRST", "A11FIRST-2", "V-A11FIRST", "Example"));
        assertThat(discharge.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(discharge.issues()).extracting(MessageIssue::location).containsExactly("PID", "PV1", "PV1-45");

        intake.receive(cancelledDischargeAt("1100", "A11FIRST", "A11FIRST-4", "V-A11FIRST", "Example"));
        intake.receive(updateAt("1200", "A11FIRST", "A11FIRST-5", "V-A11FIRST", "Married"));
        assertThat(familyNameOf("A11FIRST")).isEqualTo("Married");
        assertCancelled("V-A11FIRST");
    }

    /** One of the two is wrong, and nobody can tell which. */
    @Test
    void rejectsADischargeAndACancelledAdmissionThatContradictEachOther() {
        intake.receive(cancelledAdmissionAt("0900", "CONTRA", "CONTRA-1", "V-CONTRA", "Example"));
        InboundMessage discharge = intake.receive(dischargeAt("1000", "CONTRA", "CONTRA-2", "V-CONTRA", "Other"));
        assertRejectedAt("PV1", discharge);
        assertThat(familyNameOf("CONTRA")).isEqualTo("Example");
        assertCancelled("V-CONTRA");

        intake.receive(dischargeAt("1000", "CONTRB", "CONTRB-2", "V-CONTRB", "Example"));
        InboundMessage cancellation =
                intake.receive(cancelledAdmissionAt("0900", "CONTRB", "CONTRB-1", "V-CONTRB", "Other"));
        assertRejectedAt("PV1", cancellation);
        assertEnded("V-CONTRB");

        // Recorded after the discharge, it is a correction like any other.
        assertThat(intake.receive(cancelledAdmissionAt("1100", "CONTRB", "CONTRB-3", "V-CONTRB", "Example")).issues())
                .isEmpty();
        assertCancelled("V-CONTRB");
    }

    @Test
    void bringsAVisitBackWithANewerAdmissionAndThenEndsIt() {
        intake.receive(cancelledAdmissionAt("0800", "BACK", "BACK-1", "V-BACK", "Example"));

        // The update arrives before the admission that it follows, and has written the visit.
        intake.receive(updateAt("1000", "BACK", "BACK-3", "V-BACK", "Married"));
        assertCancelled("V-BACK");
        InboundMessage late = intake.receive(admissionAt("0900", "BACK", "BACK-2", "V-BACK", "Example"));
        assertThat(late.issues()).extracting(MessageIssue::location).containsExactly("PID", "PV1");
        assertOpen("V-BACK");

        assertThat(intake.receive(dischargeAt("1100", "BACK", "BACK-4", "V-BACK", "Married")).issues()).isEmpty();
        assertEnded("V-BACK");
    }

    @Test
    void restartsAFailedCancellationAfterANewerUpdateButNotAfterANewerAdmissionAndDischarge() throws IOException {
        intake.receive(admissionAt("0800", "A11FAIL", "A11FAIL-1", "V-A11FAIL", "Maiden"));
        InboundMessage cancelled = receiveDuringOutage(
                cancelledAdmissionAt("0900", "A11FAIL", "A11FAIL-2", "V-A11FAIL", "Maiden"));
        assertThat(cancelled.issues()).singleElement().extracting(MessageIssue::description).isEqualTo(
                "The cancelled admission could not be written to the FHIR server yet. CareBridge will try again");
        giveUp(cancelled.id());
        intake.receive(updateAt("1000", "A11FAIL", "A11FAIL-3", "V-A11FAIL", "Married"));
        assertThat(intake.retry(cancelled.id()).orElseThrow().status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(familyNameOf("A11FAIL")).isEqualTo("Married");
        assertCancelled("V-A11FAIL");

        InboundMessage outdated = receiveDuringOutage(
                cancelledAdmissionAt("1100", "A11FAIL", "A11FAIL-4", "V-A11FAIL", "Maiden"));
        giveUp(outdated.id());
        intake.receive(admissionAt("1200", "A11FAIL", "A11FAIL-5", "V-A11FAIL", "Married"));
        intake.receive(dischargeAt("1300", "A11FAIL", "A11FAIL-6", "V-A11FAIL", "Married"));
        assertThatExceptionOfType(RestartRefusedException.class).isThrownBy(() -> intake.retry(outdated.id()))
                .withMessageStartingWith("A newer message");
        assertEnded("V-A11FAIL");
    }

    /** The admission still has to say that the visit takes place, although the update has written the rest. */
    @Test
    void restartsAFailedAdmissionThatBringsAVisitBack() throws IOException {
        intake.receive(cancelledAdmissionAt("0800", "A01FAIL", "A01FAIL-1", "V-A01FAIL", "Maiden"));
        InboundMessage admission =
                receiveDuringOutage(admissionAt("0900", "A01FAIL", "A01FAIL-2", "V-A01FAIL", "Maiden"));
        giveUp(admission.id());
        intake.receive(updateAt("1000", "A01FAIL", "A01FAIL-3", "V-A01FAIL", "Married"));
        assertCancelled("V-A01FAIL");

        assertThat(intake.retry(admission.id()).orElseThrow().status()).isEqualTo(MessageStatus.SUCCEEDED);

        assertThat(familyNameOf("A01FAIL")).isEqualTo("Married");
        assertOpen("V-A01FAIL");
    }

    @Test
    void restartsAFailedDischargeForItsEndAfterANewerUpdate() throws IOException {
        intake.receive(admissionAt("0800", "RESUME", "RESUME-1", "V-RESUME", "Maiden"));
        InboundMessage discharge = receiveDuringOutage(dischargeAt("0900", "RESUME", "RESUME-2", "V-RESUME", "Maiden"));
        giveUp(discharge.id());
        assertThat(intake.receive(updateAt("1000", "RESUME", "RESUME-3", "V-RESUME", "Married")).status())
                .isEqualTo(MessageStatus.SUCCEEDED);

        InboundMessage restarted = intake.retry(discharge.id()).orElseThrow();

        assertThat(restarted.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(restarted.issues()).extracting(MessageIssue::location).containsExactly("PID", "PV1");
        assertThat(familyNameOf("RESUME")).isEqualTo("Married");
        assertEnded("V-RESUME");
    }

    /** 2026-12-19 agrees with 08:15 on that day, and says less. */
    @Test
    void keepsTheKnownTimesIfAnUpdateHasALessPreciseOne() {
        intake.receive(dischargeAt("0900", "DAY", "DAY-1", "V-DAY", "Example"));

        InboundMessage update = intake.receive(text(updateAt("1000", "DAY", "DAY-2", "V-DAY", "Married"))
                .replace("|202612190815\r", "|20261219\r").getBytes(StandardCharsets.US_ASCII));

        assertThat(update.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(update.issues()).isEmpty();
        assertEnded("V-DAY");
    }

    /** HL7 asks for PV1-45 only if the discharge happened at another time than the event. */
    @Test
    void takesTheDischargeTimeFromTheEventIfThereIsNoOther() {
        InboundMessage discharge = intake.receive(text(dischargeAt("0900", "EVENT", "EVENT-1", "V-EVENT", "Example"))
                .replace("|202612190815|202612191640\r", "|202612190815\r")
                .replace("EVN||202612180900\r", "EVN||202612180900||||202612191640\r")
                .getBytes(StandardCharsets.US_ASCII));

        assertThat(discharge.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(discharge.issues()).isEmpty();
        assertEnded("V-EVENT");
    }

    /** An empty PV1-45 says nothing, so only removing the end opens the visit again. */
    @Test
    void doesNotReopenAVisitWithANewerUpdateUnlessItRemovesTheEnd() {
        intake.receive(admissionAt("0800", "AFTER", "AFTER-1", "V-AFTER", "Maiden"));
        intake.receive(dischargeAt("0900", "AFTER", "AFTER-2", "V-AFTER", "Maiden"));

        InboundMessage update = intake.receive(updateAt("1000", "AFTER", "AFTER-3", "V-AFTER", "Married"));

        assertThat(update.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(update.issues()).isEmpty();
        assertThat(familyNameOf("AFTER")).isEqualTo("Married");
        assertEnded("V-AFTER");

        intake.receive(withoutEnd(updateAt("1100", "AFTER", "AFTER-4", "V-AFTER", "Married")));
        assertThat(visit("V-AFTER").getStatus()).isEqualTo(Encounter.EncounterStatus.INPROGRESS);
        assertThat(visit("V-AFTER").getPeriod().hasEnd()).isFalse();
    }

    /** The admission system decides who is a patient, unlike the laboratory. */
    @Test
    void usesOnlyTheVisitOfALateAdmissionAfterAnUpdateThatCreatedThePatient() {
        InboundMessage update = intake.receive(withoutVisit(updateAt("1000", "PERSON", "PERSON-2", "V-PERSON", "Married")));
        assertThat(update.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(update.issues()).isEmpty();
        assertThat(familyNameOf("PERSON")).isEqualTo("Married");
        assertThat(find(Encounter.class, "https://hospital-a.example/visit|V-PERSON")).isEmpty();

        InboundMessage late = intake.receive(admissionAt("0900", "PERSON", "PERSON-1", "V-PERSON", "Maiden"));

        assertOnlyTheVisitWasUsed(late);
        assertThat(familyNameOf("PERSON")).isEqualTo("Married");
        assertThat(visit("V-PERSON").getStatus()).isEqualTo(Encounter.EncounterStatus.INPROGRESS);
    }

    @Test
    void createsThePatientAndTheVisitFromADischarge() {
        InboundMessage discharge = intake.receive(dischargeAt("1000", "UNSEEN", "UNSEEN", "V-UNSEEN", "Example"));

        assertThat(discharge.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(discharge.issues()).isEmpty();
        assertThat(familyNameOf("UNSEEN")).isEqualTo("Example");
        assertEnded("V-UNSEEN");
    }

    @Test
    void createsThePatientAndAnOpenVisitFromACancelledDischarge() {
        InboundMessage cancelled =
                intake.receive(cancelledDischargeAt("1000", "UNSEENA13", "UNSEENA13", "V-UNSEENA13", "Example"));

        assertThat(cancelled.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(cancelled.issues()).isEmpty();
        assertThat(familyNameOf("UNSEENA13")).isEqualTo("Example");
        assertOpen("V-UNSEENA13");
    }

    @Test
    void checksWhomAMessageAboutAKnownVisitIsAbout() {
        intake.receive(admissionAt("0800", "CHECKED", "CHECKED-1", "V-CHECKED", "Example"));
        intake.receive(admissionAt("0800", "OWNER", "OWNER-1", "V-OWNER", "Owner"));
        List<byte[]> otherBirthDate = List.of(
                updateAt("1000", "CHECKED", "CHECKED-2", "V-CHECKED", "Other"),
                withoutVisit(updateAt("1000", "CHECKED", "CHECKED-3", "V-CHECKED", "Other")),
                dischargeAt("1000", "CHECKED", "CHECKED-4", "V-CHECKED", "Other"),
                cancelledDischargeAt("1000", "CHECKED", "CHECKED-7", "V-CHECKED", "Other"),
                cancelledAdmissionAt("1000", "CHECKED", "CHECKED-9", "V-CHECKED", "Other"));
        List<byte[]> otherVisit = List.of(
                updateAt("1000", "CHECKED", "CHECKED-5", "V-OWNER", "Other"),
                dischargeAt("1000", "CHECKED", "CHECKED-6", "V-OWNER", "Other"),
                cancelledDischargeAt("1000", "CHECKED", "CHECKED-8", "V-OWNER", "Other"),
                cancelledAdmissionAt("1000", "CHECKED", "CHECKED-10", "V-OWNER", "Other"));

        for (byte[] message : otherBirthDate) {
            InboundMessage rejected = intake.receive(
                    text(message).replace("19700517", "19800101").getBytes(StandardCharsets.US_ASCII));
            assertThat(rejected.status()).isEqualTo(MessageStatus.REJECTED);
            assertThat(rejected.issues()).extracting(MessageIssue::location).containsExactly("PID-7");
        }
        for (byte[] message : otherVisit) {
            InboundMessage rejected = intake.receive(message);
            assertThat(rejected.status()).isEqualTo(MessageStatus.REJECTED);
            assertThat(rejected.issues()).extracting(MessageIssue::location).containsExactly("PV1-19");
        }
        assertWrittenOnce("CHECKED");
        assertWrittenOnce("OWNER");
    }

    @Test
    void deliversAnAdmissionAndItsDischargeInOrderAfterAnOutage() throws IOException {
        InboundMessage admission = receiveDuringOutage(admissionAt("0900", "STAY", "STAY-1", "V-STAY", "Example"));
        InboundMessage discharge = intake.receive(dischargeAt("1000", "STAY", "STAY-2", "V-STAY", "Example"));
        assertThat(discharge.status()).isEqualTo(MessageStatus.WAITING);

        retryUntilWritten(admission.id());
        worker.processDueMessages();

        assertThat(messages.find(discharge.id()).orElseThrow().status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertEnded("V-STAY");
    }

    @Test
    void restartsAFailedResultAfterTheAdmissionThatWasMissing() {
        InboundMessage result = intake.receive(labResults("ORPHAN"));
        assertThat(result.status()).isEqualTo(MessageStatus.FAILED);
        assertThat(find(Patient.class, "https://hospital-a.example/mrn|ORPHAN")).isEmpty();

        // It does not have to wait for the result.
        assertThat(intake.receive(admission("ORPHAN")).status()).isEqualTo(MessageStatus.SUCCEEDED);

        assertThat(intake.retry(result.id()).orElseThrow().status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertResultsWrittenOnce("ORPHAN");
    }

    @Test
    void deliversResultsAndTheirCorrectionInOrderAfterAnOutage() throws IOException {
        intake.receive(admission("LABDOWN"));
        InboundMessage original = receiveDuringOutage(labResults("LABDOWN"));
        assertThat(original.issues()).singleElement().extracting(MessageIssue::description).isEqualTo(
                "The lab results could not be written to the FHIR server yet. CareBridge will try again");
        InboundMessage correction = intake.receive(correction("LABDOWN"));
        assertThat(correction.status()).isEqualTo(MessageStatus.WAITING);
        worker.processDueMessages();
        assertThat(find(Observation.class, potassium("LABDOWN"))).as("not before the original").isEmpty();

        retryUntilWritten(original.id());
        worker.processDueMessages();

        InboundMessage corrected = messages.find(correction.id()).orElseThrow();
        assertThat(corrected.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(corrected.issues()).as("the original was there").isEmpty();
        assertPotassium("LABDOWN", ObservationStatus.CORRECTED, "4.30", "2");
        Observation first = direct.read().resource(Observation.class).withIdAndVersion(
                find(Observation.class, potassium("LABDOWN")).getFirst().getIdElement().getIdPart(), "1").execute();
        assertThat(first.getStatus()).isEqualTo(ObservationStatus.FINAL);
        assertThat(first.getValueQuantity().getValue().toPlainString()).isEqualTo("5.30");
    }

    @Test
    void writesResultsOnceWhenTheResponseIsLost() throws IOException {
        intake.receive(admission("LABLOST"));
        InboundMessage original = receiveAndLoseTheResponse(labResults("LABLOST"));
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertResultsWrittenOnce("LABLOST"));
        retryUntilWritten(original.id());
        assertResultsWrittenOnce("LABLOST");

        InboundMessage correction = receiveAndLoseTheResponse(correction("LABLOST"));
        await().atMost(Duration.ofSeconds(20)).untilAsserted(
                () -> assertPotassium("LABLOST", ObservationStatus.CORRECTED, "4.30", "2"));
        retryUntilWritten(correction.id());
        assertPotassium("LABLOST", ObservationStatus.CORRECTED, "4.30", "2");
    }

    @Test
    void neverUndoesACorrectionWithItsOriginal() throws IOException {
        intake.receive(admission("LABUNDO"));
        InboundMessage original = receiveDuringOutage(labResults("LABUNDO"));
        giveUp(original.id());

        InboundMessage correction = intake.receive(correction("LABUNDO"));
        assertThat(correction.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(correction.issues()).extracting(MessageIssue::code)
                .containsExactly(MessageIssue.Code.UNKNOWN_RESULT);

        assertThatExceptionOfType(RestartRefusedException.class).isThrownBy(() -> intake.retry(original.id()))
                .withMessageStartingWith("A newer message");
        assertPotassium("LABUNDO", ObservationStatus.CORRECTED, "4.30", "1");
    }

    /** The server has merged them, but nobody has recorded that. Until then, messages for both patients wait. */
    @Test
    void recognizesAMergeWhoseResponseWasLost() throws IOException {
        intake.receive(admission("MERGELOST-A"));
        intake.receive(admission("MERGELOST-B"));

        InboundMessage merge = receiveAndLoseTheResponse(merge("MERGELOST-A", "MERGELOST-B"));
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertMergedOnce("MERGELOST-A", "MERGELOST-B"));
        InboundMessage late = intake.receive(admission("MERGELOST-B", "MERGELOST-3", "Example"));
        assertThat(late.status()).isEqualTo(MessageStatus.WAITING);

        retryUntilWritten(merge.id());
        worker.processDueMessages();

        assertThat(messages.find(merge.id()).orElseThrow().issues()).isEmpty();
        assertMergedOnce("MERGELOST-A", "MERGELOST-B");
        assertThat(messages.find(late.id()).orElseThrow().status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(visit("V-MERGELOST-3").getSubject().getReference())
                .isEqualTo(visit("V-MERGELOST-A").getSubject().getReference());
    }

    @Test
    void mergesAfterAnOutage() throws IOException {
        intake.receive(admission("MERGEOUT-A"));
        intake.receive(admission("MERGEOUT-B"));

        InboundMessage merge = receiveDuringOutage(merge("MERGEOUT-A", "MERGEOUT-B"));
        // Both patients wait, or this one could change the visit before it has moved.
        InboundMessage survivor = intake.receive(admission("MERGEOUT-A", "MERGEOUT-3", "Married"));
        InboundMessage retired = intake.receive(admission("MERGEOUT-B", "MERGEOUT-4", "Maiden"));
        assertThat(List.of(survivor.status(), retired.status())).containsOnly(MessageStatus.WAITING);

        retryUntilWritten(merge.id());
        worker.processDueMessages();

        assertThat(messages.find(survivor.id()).orElseThrow().issues()).isEmpty();
        assertThat(messages.find(retired.id()).orElseThrow().issues()).singleElement()
                .extracting(MessageIssue::code).isEqualTo(MessageIssue.Code.RETIRED_NUMBER);
        assertThat(familyNameOf("MERGEOUT-A")).isEqualTo("Married");
        assertThat(visit("V-MERGEOUT-4").getSubject().getReference())
                .isEqualTo(visit("V-MERGEOUT-3").getSubject().getReference());
    }

    /** A merge that can never work gives the same answer, 500 (ADR 26). This one must not be given up. */
    @Test
    void mergesAfterTheServerHasAnsweredWith500() {
        intake.receive(admission("MERGE500-A"));
        intake.receive(admission("MERGE500-B"));

        FHIR.refuseWrites();
        InboundMessage merge;
        try {
            merge = intake.receive(merge("MERGE500-A", "MERGE500-B"));
            makeDue(merge.id());
            worker.processDueMessages();
        } finally {
            FHIR.allowWrites();
        }
        assertThat(messages.find(merge.id()).orElseThrow().status()).isEqualTo(MessageStatus.RETRY_PENDING);
        assertThat(messages.findAttempts(merge.id())).hasSize(2).allSatisfy(attempt -> {
            assertThat(attempt.outcome()).isEqualTo(Outcome.TEMPORARY_FAILURE);
            assertThat(attempt.reason()).isEqualTo("The FHIR server answered with HTTP 500");
        });

        retryUntilWritten(merge.id());
        assertMergedOnce("MERGE500-A", "MERGE500-B");
    }

    /** The visit has moved, and neither patient was changed a second time. */
    private static void assertMergedOnce(String survivor, String retired) {
        assertThat(find(Patient.class, "https://hospital-a.example/mrn|" + survivor)).singleElement()
                .satisfies(patient -> {
                    assertThat(patient.getMeta().getVersionId()).isEqualTo("2");
                    assertThat(patient.getLink()).hasSize(1);
                    assertThat(visit("V-" + retired).getSubject().getReferenceElement().getIdPart())
                            .isEqualTo(patient.getIdElement().getIdPart());
                });
        assertThat(visit("V-" + retired).getMeta().getVersionId()).isEqualTo("2");
    }

    private static byte[] merge(String survivor, String retired) {
        return fixture("adt-a40-merge.hl7")
                .replace("MSG00010", survivor + "-M")
                .replace("12345^^^", survivor + "^^^")
                .replace("67890^^^", retired + "^^^")
                .getBytes(StandardCharsets.US_ASCII);
    }

    /** Lets a write reach the server, but nothing come back. */
    private static final class LoseResponseToNextWrite implements IClientInterceptor {

        @Override
        public void interceptRequest(IHttpRequest request) {
            if (FhirRequests.isWrite(request)) {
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

    /** CareBridge cannot know it, but the write arrives. */
    private InboundMessage receiveAndLoseTheResponse(byte[] payload) throws IOException {
        var loseResponse = new LoseResponseToNextWrite();
        fhirClient.registerInterceptor(loseResponse);
        InboundMessage uncertain;
        try {
            uncertain = intake.receive(payload);
        } finally {
            fhirClient.unregisterInterceptor(loseResponse);
            connection.toxics().get("lose-response").remove();
        }
        assertThat(uncertain.status()).isEqualTo(MessageStatus.RETRY_PENDING);
        assertThat(messages.findAttempts(uncertain.id())).singleElement()
                .extracting(ProcessingAttempt::reason).asString().contains("SocketTimeoutException");
        return uncertain;
    }

    private InboundMessage receiveDuringOutage(byte[] payload) throws IOException {
        connection.disable();
        try {
            InboundMessage message = intake.receive(payload);
            assertThat(message.status()).isEqualTo(MessageStatus.RETRY_PENDING);
            return message;
        } finally {
            connection.enable();
        }
    }

    /** Skips to the last attempt, and lets that one fail as well. */
    private void giveUp(UUID id) throws IOException {
        jdbc.sql("update inbound_message set attempt = 99, due_at = now() where id = :id").param("id", id).update();
        connection.disable();
        try {
            worker.processDueMessages();
        } finally {
            connection.enable();
        }
        assertThat(messages.find(id).orElseThrow().status()).isEqualTo(MessageStatus.FAILED);
    }

    private static void assertOnlyTheVisitWasUsed(InboundMessage message) {
        assertThat(message.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(message.issues()).singleElement().satisfies(issue -> {
            assertThat(issue.isError()).isFalse();
            assertThat(issue.code()).isEqualTo(MessageIssue.Code.SUPERSEDED);
            assertThat(issue.location()).isEqualTo("PID");
        });
    }

    private static void assertEnded(String visitNumber) {
        Encounter visit = visit(visitNumber);
        assertThat(visit.getStatus()).isEqualTo(Encounter.EncounterStatus.FINISHED);
        assertThat(visit.getPeriod().getStartElement().getValueAsString()).isEqualTo("2026-12-19T08:15:00-05:00");
        assertThat(visit.getPeriod().getEndElement().getValueAsString()).isEqualTo("2026-12-19T16:40:00-05:00");
    }

    private static void assertOpen(String visitNumber) {
        Encounter visit = visit(visitNumber);
        assertThat(visit.getStatus()).isEqualTo(Encounter.EncounterStatus.INPROGRESS);
        assertThat(visit.getPeriod().hasEnd()).isFalse();
    }

    private static void assertCancelled(String visitNumber) {
        Encounter visit = visit(visitNumber);
        assertThat(visit.getStatus()).isEqualTo(Encounter.EncounterStatus.CANCELLED);
        assertThat(visit.getPeriod().hasEnd()).isFalse();
    }

    private static void assertRejectedAt(String location, InboundMessage message) {
        assertThat(message.status()).isEqualTo(MessageStatus.REJECTED);
        assertThat(message.issues()).filteredOn(MessageIssue::isError).singleElement()
                .extracting(MessageIssue::location).isEqualTo(location);
    }

    private static Encounter visit(String visitNumber) {
        List<Encounter> visits = find(Encounter.class, "https://hospital-a.example/visit|" + visitNumber);
        assertThat(visits).hasSize(1);
        return visits.getFirst();
    }

    private static String familyNameOf(String recordNumber) {
        List<Patient> patients = find(Patient.class, "https://hospital-a.example/mrn|" + recordNumber);
        assertThat(patients).hasSize(1);
        return patients.getFirst().getNameFirstRep().getFamily();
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

    /** A final report with its four results, none of them changed after it was created. */
    private static void assertResultsWrittenOnce(String name) {
        assertThat(find(DiagnosticReport.class, "https://hospital-a.example/lab1/order|" + name)).singleElement()
                .satisfies(report -> {
                    assertThat(report.getStatus()).isEqualTo(DiagnosticReportStatus.FINAL);
                    assertThat(report.getMeta().getVersionId()).isEqualTo("1");
                    assertThat(report.getResult()).hasSize(4);
                });
        assertPotassium(name, ObservationStatus.FINAL, "5.30", "1");
    }

    private static void assertPotassium(String name, ObservationStatus status, String value, String version) {
        assertThat(find(Observation.class, potassium(name))).singleElement().satisfies(result -> {
            assertThat(result.getStatus()).isEqualTo(status);
            assertThat(result.getValueQuantity().getValue().toPlainString()).isEqualTo(value);
            assertThat(result.getMeta().getVersionId()).isEqualTo(version);
        });
    }

    /** The identifier of the result that the example correction is about. */
    private static String potassium(String name) {
        return "https://hospital-a.example/lab1/result|" + name + "/LN/2823-3/1";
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
        return admission(name, name, "Example");
    }

    private static byte[] admission(String recordNumber, String name, String familyName) {
        return fixture("adt-a01-admission.hl7")
                .replace("MSG00001", name)
                .replace("12345^^^", recordNumber + "^^^")
                .replace("Example^Ada", familyName + "^Ada")
                .replace("V9001^^^", "V-" + name + "^^^")
                .getBytes(StandardCharsets.US_ASCII);
    }

    /** @param recordedAt the hour and minute on 18 December, in New York */
    private static byte[] admissionAt(
            String recordedAt, String recordNumber, String name, String visitNumber, String familyName) {
        return text(admission(recordNumber, name, familyName))
                .replace("EVN||20261219083000", "EVN||20261218" + recordedAt)
                .replace("V-" + name + "^^^", visitNumber + "^^^")
                .getBytes(StandardCharsets.US_ASCII);
    }

    /** The same for an update. It has the visit, and does not mention its end. */
    private static byte[] updateAt(
            String recordedAt, String recordNumber, String name, String visitNumber, String familyName) {
        return text(admissionAt(recordedAt, recordNumber, name, visitNumber, familyName))
                .replace("ADT^A01^ADT_A01", "ADT^A08^ADT_A01")
                .getBytes(StandardCharsets.US_ASCII);
    }

    /** The same for a discharge at 16:40. */
    private static byte[] dischargeAt(
            String recordedAt, String recordNumber, String name, String visitNumber, String familyName) {
        return text(admissionAt(recordedAt, recordNumber, name, visitNumber, familyName))
                .replace("ADT^A01^ADT_A01", "ADT^A03^ADT_A03")
                .replace("|202612190815\r", "|202612190815|202612191640\r")
                .getBytes(StandardCharsets.US_ASCII);
    }

    /** The same for a cancelled discharge. It does not mention the end, because the event says enough. */
    private static byte[] cancelledDischargeAt(
            String recordedAt, String recordNumber, String name, String visitNumber, String familyName) {
        return text(admissionAt(recordedAt, recordNumber, name, visitNumber, familyName))
                .replace("ADT^A01^ADT_A01", "ADT^A13^ADT_A01")
                .getBytes(StandardCharsets.US_ASCII);
    }

    /** The same for a cancelled admission. */
    private static byte[] cancelledAdmissionAt(
            String recordedAt, String recordNumber, String name, String visitNumber, String familyName) {
        return text(admissionAt(recordedAt, recordNumber, name, visitNumber, familyName))
                .replace("ADT^A01^ADT_A01", "ADT^A11^ADT_A09")
                .getBytes(StandardCharsets.US_ASCII);
    }

    /** The same, but with {@code ""} in PV1-45: the visit has not ended. */
    private static byte[] withoutEnd(byte[] update) {
        return text(update).replace("|202612190815\r", "|202612190815|\"\"\r").getBytes(StandardCharsets.US_ASCII);
    }

    /** HL7 requires the segment and a class in any case. N means that there is no visit. */
    private static byte[] withoutVisit(byte[] update) {
        return text(update).replaceFirst("PV1[^\r]*\r", "PV1|1|N\r").getBytes(StandardCharsets.US_ASCII);
    }

    private static String text(byte[] message) {
        return new String(message, StandardCharsets.US_ASCII);
    }

    /** The example results for the patient of {@link #admission(String)}, in an order with the same name. */
    private static byte[] labResults(String name) {
        return labResults("oru-r01-electrolytes.hl7", name);
    }

    /** Corrects the potassium from 5.30 to 4.30. */
    private static byte[] correction(String name) {
        return labResults("oru-r01-electrolytes-correction.hl7", name);
    }

    private static byte[] labResults(String fixture, String name) {
        return fixture(fixture)
                .replace("|LAB0000", "|" + name + "-")
                .replace("L26-1001", name)
                .replace("12345^^^", name + "^^^")
                .replace("V9001^^^", "V-" + name + "^^^")
                .getBytes(StandardCharsets.US_ASCII);
    }

    private static String fixture(String name) {
        try {
            return Files.readString(ComposeFile.REPO_ROOT.resolve("fixtures/hl7").resolve(name));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
