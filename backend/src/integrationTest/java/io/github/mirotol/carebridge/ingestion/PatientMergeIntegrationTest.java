package io.github.mirotol.carebridge.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.hl7.fhir.r4.model.AllergyIntolerance;
import org.hl7.fhir.r4.model.Appointment;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Bundle.BundleType;
import org.hl7.fhir.r4.model.Bundle.HTTPVerb;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Encounter.EncounterStatus;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Identifier.IdentifierUse;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Parameters;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Patient.LinkType;
import org.hl7.fhir.r4.model.Practitioner;
import org.hl7.fhir.r4.model.Provenance;
import org.hl7.fhir.r4.model.Reference;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.api.CacheControlDirective;
import ca.uhn.fhir.rest.client.api.IClientInterceptor;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.client.api.IHttpRequest;
import ca.uhn.fhir.rest.client.api.IHttpResponse;
import ca.uhn.fhir.rest.server.exceptions.InvalidRequestException;
import io.github.mirotol.carebridge.ComposeFile;
import io.github.mirotol.carebridge.audit.Actor;
import io.github.mirotol.carebridge.fhir.FhirRequests;
import io.github.mirotol.carebridge.fhir.FhirStack;
import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageIssue.Code;
import io.github.mirotol.carebridge.messaging.MessageStatus;
import io.github.mirotol.carebridge.messaging.MessageStore;
import io.github.mirotol.carebridge.messaging.RestartRefusedException;

/**
 * Merges patients on a real FHIR server. The server's operation for that is not in its documentation, so these tests
 * also guard everything that CareBridge expects of it (ADR 26). {@link RecoveryIntegrationTest} has the merges with a
 * broken connection.
 *
 * <p>Each test has patients of its own, with record numbers that start with the same word.
 */
@SpringBootTest(webEnvironment = WebEnvironment.NONE, properties = "carebridge.retry.poll-interval=1h")
class PatientMergeIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Database {

        @Bean
        @ServiceConnection
        PostgreSQLContainer appDatabase() {
            return new PostgreSQLContainer(ComposeFile.image("app-db"));
        }
    }

    private static final String MRN = "https://hospital-a.example/mrn";
    private static final String VISIT = "https://hospital-a.example/visit";
    private static final String BORN = "19700517";
    private static final FhirStack FHIR = new FhirStack();
    private static IGenericClient direct;

    @DynamicPropertySource
    static void fhirServer(DynamicPropertyRegistry registry) {
        registry.add("carebridge.fhir.base-url", FHIR::baseUrl);
    }

    @BeforeAll
    static void start() {
        FHIR.start();
        direct = FhirContext.forR4().newRestfulGenericClient(FHIR.baseUrl());
    }

    @AfterAll
    static void stop() {
        FHIR.close();
    }

    @Autowired
    private MessageIntake intake;

    @Autowired
    private MessageStore messages;

    @Autowired
    private BirthDateApproval approval;

    @Autowired
    private IGenericClient fhirClient;

    @Test
    void movesEverythingToTheSurvivorAndRetiresTheOther() {
        admit("ALL-A", "ALL-B");
        send(labResults("ALL-B", "ALL-L"));
        String survivor = idOf("ALL-A");
        String retired = idOf("ALL-B");
        // CareBridge knows nothing about these. One left behind could be a danger to the patient.
        var allergy = new AllergyIntolerance().setPatient(new Reference("Patient/" + retired));
        String allergyId = direct.create().resource(allergy).execute().getId().getIdPart();

        InboundMessage merge = send(merge("ALL-A", "ALL-B"));

        assertThat(merge.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(merge.issues()).isEmpty();
        assertThat(patientOf("V-ALL-B")).isEqualTo(survivor);
        assertThat(only(DiagnosticReport.class, "https://hospital-a.example/lab1/order|ALL-L").getSubject()
                .getReferenceElement().getIdPart()).isEqualTo(survivor);
        assertThat(search(Observation.class, "subject=Patient/" + survivor)).hasSize(4);
        assertThat(direct.read().resource(AllergyIntolerance.class).withId(allergyId).execute().getPatient()
                .getReferenceElement().getIdPart()).isEqualTo(survivor);

        Patient left = read(retired);
        assertThat(left.getActive()).isFalse();
        assertLinks(left, LinkType.REPLACEDBY, survivor);
        Patient kept = read(survivor);
        assertLinks(kept, LinkType.REPLACES, retired);
        assertThat(kept.getNameFirstRep().getFamily()).isEqualTo("Example");
        assertThat(kept.getIdentifier()).filteredOn(identifier -> identifier.getUse() == IdentifierUse.OLD)
                .extracting(Identifier::getValue).containsExactly("ALL-B");
        // So both are found by the retired number, but only one by the other.
        assertThat(ids("ALL-B")).containsExactlyInAnyOrder(survivor, retired);
        assertThat(ids("ALL-A")).containsExactly(survivor);
        assertThat(search(Provenance.class, "target=Patient/" + survivor)).singleElement()
                .satisfies(trace -> assertThat(trace.getActivity().getCodingFirstRep().getCode()).isEqualTo("merge"));
    }

    @Test
    void neverMergesPeopleWithDifferentBirthDates() {
        send(admission("BORN-A", "BORN-1", "Example", BORN));
        send(admission("BORN-B", "BORN-2", "Other", "19700715"));

        assertRejected(send(merge("BORN-A", "BORN-B")), Code.AMBIGUOUS_PATIENT, "PID-7");
        assertRejected(send(merge("BORN-A", "BORN-B", "BORN-M2", "")), Code.AMBIGUOUS_PATIENT, "PID-7");
        assertNotMerged("BORN-A", "BORN-B");

        // The way out: somebody corrects the date, and the hospital sends the merge again.
        InboundMessage correction = send(update("BORN-B", "BORN-2", "BORN-C", BORN));
        assertThat(approval.approve(correction.id(), Actor.user("sam")).orElseThrow().status())
                .isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(send(merge("BORN-A", "BORN-B", "BORN-M3", BORN)).status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(patientOf("V-BORN-2")).isEqualTo(idOf("BORN-A"));
    }

    /** Otherwise, a late message would create the duplicate after all. */
    @Test
    void remembersAMergeOfAPatientThatNobodyKnows() {
        InboundMessage merge = send(merge("NOBODY-A", "NOBODY-B"));
        assertThat(merge.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertWarning(merge, Code.UNKNOWN_PATIENT, "MRG-1");

        InboundMessage early = send(admission("NOBODY-B", "NOBODY-2", "Maiden", BORN));
        assertThat(early.status()).isEqualTo(MessageStatus.FAILED);
        assertThat(ids("NOBODY-B")).isEmpty();
        assertThat(ids("NOBODY-A")).isEmpty();

        send(admission("NOBODY-A", "NOBODY-1", "Married", BORN));
        InboundMessage retried = intake.retry(early.id()).orElseThrow();
        assertThat(retried.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertWarning(retried, Code.RETIRED_NUMBER, "PID-3");
        assertThat(patientOf("V-NOBODY-2")).isEqualTo(idOf("NOBODY-A"));
        assertThat(ids("NOBODY-B")).isEmpty();
    }

    @Test
    void waitsForTheAdmissionOfTheSurvivor() {
        send(admission("LATER-B", "LATER-2", "Maiden", BORN));
        InboundMessage merge = send(merge("LATER-A", "LATER-B"));
        assertThat(merge.status()).isEqualTo(MessageStatus.FAILED);
        assertThat(merge.issues()).singleElement().extracting(MessageIssue::code).isEqualTo(Code.UNKNOWN_PATIENT);

        send(admission("LATER-A", "LATER-1", "Married", BORN));
        assertThat(intake.retry(merge.id()).orElseThrow().status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(patientOf("V-LATER-2")).isEqualTo(idOf("LATER-A"));
    }

    @Test
    void acceptsTheSameMergeAgainAndNoOtherForARetiredNumber() {
        admit("AGAIN-A", "AGAIN-B", "AGAIN-C");
        send(merge("AGAIN-A", "AGAIN-B"));
        String version = read(idOf("AGAIN-A")).getMeta().getVersionId();

        InboundMessage again = send(merge("AGAIN-A", "AGAIN-B", "AGAIN-M2", BORN));
        assertThat(again.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(again.issues()).isEmpty();
        assertThat(read(idOf("AGAIN-A")).getMeta().getVersionId()).isEqualTo(version);

        assertRejected(send(merge("AGAIN-C", "AGAIN-B")), Code.RETIRED_NUMBER, "MRG-1");
        assertRejected(send(merge("AGAIN-B", "AGAIN-C")), Code.RETIRED_NUMBER, "PID-3");
        assertRejected(send(merge("AGAIN-B", "AGAIN-A")), Code.RETIRED_NUMBER, "PID-3");
        assertNotMerged("AGAIN-A", "AGAIN-C");
    }

    /** B into A, and A into Z. After that, messages with any of the three numbers are about the same patient. */
    @Test
    void mergesAPatientWhoHasSurvivedAMerge() {
        admit("CHAIN-A", "CHAIN-B", "CHAIN-Z");
        String retiredFirst = idOf("CHAIN-B");
        send(merge("CHAIN-A", "CHAIN-B"));
        String retiredSecond = idOf("CHAIN-A");
        assertThat(send(merge("CHAIN-Z", "CHAIN-A")).status()).isEqualTo(MessageStatus.SUCCEEDED);

        String survivor = idOf("CHAIN-Z");
        assertThat(patientOf("V-CHAIN-A")).isEqualTo(survivor);
        assertThat(patientOf("V-CHAIN-B")).isEqualTo(survivor);
        assertLinks(read(retiredFirst), LinkType.REPLACEDBY, survivor);
        assertLinks(read(retiredSecond), LinkType.REPLACEDBY, survivor);

        for (String number : List.of("CHAIN-A", "CHAIN-B", "CHAIN-Z")) {
            InboundMessage late = send(admission(number, number + "-9", "Late", BORN));
            assertThat(late.status()).isEqualTo(MessageStatus.SUCCEEDED);
            assertThat(patientOf("V-" + number + "-9")).isEqualTo(survivor);
        }
        InboundMessage again = send(merge("CHAIN-Z", "CHAIN-B"));
        assertThat(again.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(again.issues()).isEmpty();
    }

    /**
     * The server cannot do these at version 9.0.0, and moves nothing. If this test fails after an upgrade, that is good
     * news: ADR 26 and the mapping document can lose a restriction.
     */
    @Test
    void givesUpAtOnceOnWhatTheServerCannotMove() {
        admit("CANNOT-A", "CANNOT-B", "CANNOT-C", "CANNOT-D", "CANNOT-E", "CANNOT-F");
        send(merge("CANNOT-B", "CANNOT-A"));
        send(merge("CANNOT-C", "CANNOT-B"));
        assertFailedAtOnce(send(merge("CANNOT-D", "CANNOT-C")), "HTTP 400");
        assertNotMerged("CANNOT-D", "CANNOT-C");

        var doctor = new Reference(
                direct.create().resource(new Practitioner()).execute().getId().toUnqualifiedVersionless());
        var appointment = new Appointment().setStatus(Appointment.AppointmentStatus.BOOKED);
        for (Reference actor : List.of(new Reference("Patient/" + idOf("CANNOT-F")), doctor)) {
            appointment.addParticipant().setActor(actor).setStatus(Appointment.ParticipationStatus.ACCEPTED);
        }
        direct.create().resource(appointment).execute();
        assertFailedAtOnce(send(merge("CANNOT-E", "CANNOT-F")), "HTTP 400");
        assertNotMerged("CANNOT-E", "CANNOT-F");
    }

    @Test
    void givesUpAtOnceOnARecordAboveTheLimit() {
        admit("LARGE-A", "LARGE-B");
        addResults("LARGE-B", 512);

        assertFailedAtOnce(send(merge("LARGE-A", "LARGE-B")), "More than 512 resources");

        assertNotMerged("LARGE-A", "LARGE-B");
        // Nobody has to wait for it.
        InboundMessage next = send(admission("LARGE-B", "LARGE-3", "Example", BORN));
        assertThat(next.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(patientOf("V-LARGE-3")).isEqualTo(idOf("LARGE-B"));
    }

    @Test
    void givesUpAtOnceIfTheSurvivorHasALinkToTheOther() {
        admit("LINKED-A", "LINKED-B");
        Patient survivor = read(idOf("LINKED-A"));
        survivor.addLink().setType(LinkType.SEEALSO).setOther(new Reference("Patient/" + idOf("LINKED-B")));
        direct.update().resource(survivor).execute();

        assertFailedAtOnce(send(merge("LINKED-A", "LINKED-B")), "link");
        assertNotMerged("LINKED-A", "LINKED-B");
    }

    /**
     * The server answers 500, as in an outage. If this test fails after an upgrade because the merge succeeds, that is
     * good news, as above.
     */
    @Test
    void givesUpAtOnceIfAContainedResourceRefersToTheRetiredPatientToo() {
        admit("INSIDE-A", "INSIDE-B");
        String retired = idOf("INSIDE-B");
        DiagnosticReport report = reportWithAContainedResult(retired).setSubject(new Reference("Patient/" + retired));
        String reportId = direct.create().resource(report).execute().getId().getIdPart();
        DiagnosticReport other = report.copy();
        other.setId("DiagnosticReport/chosen-by-another-system");
        direct.update().resource(other).execute();

        InboundMessage merge = send(merge("INSIDE-A", "INSIDE-B"));

        assertFailedAtOnce(merge, "inside a contained resource");
        assertThat(messages.findAttempts(merge.id()).getFirst().reason())
                .contains("DiagnosticReport/" + reportId, "DiagnosticReport (with an ID that is not shown)")
                .doesNotContain("chosen-by-another-system");
        assertNotMerged("INSIDE-A", "INSIDE-B");
        assertThat(read(DiagnosticReport.class, reportId).getSubject().getReference()).isEqualTo("Patient/" + retired);
        // Nobody has to wait for it.
        for (String number : List.of("INSIDE-A", "INSIDE-B")) {
            assertThat(send(admission(number, number + "-3", "Example", BORN)).status())
                    .isEqualTo(MessageStatus.SUCCEEDED);
        }

        // What the operator can do about it.
        for (String id : List.of(reportId, "chosen-by-another-system")) {
            DiagnosticReport changed = read(DiagnosticReport.class, id);
            ((Observation) changed.getContained().getFirst()).setSubject(null);
            direct.update().resource(changed).execute();
        }
        assertThat(intake.retry(merge.id()).orElseThrow().status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(patientOf("V-INSIDE-B-3")).isEqualTo(idOf("INSIDE-A"));
        assertThat(read(DiagnosticReport.class, reportId).getSubject().getReference())
                .isEqualTo("Patient/" + idOf("INSIDE-A"));
    }

    /** The record that the server keeps of such a merge contains a reference to the survivor. */
    @Test
    void givesUpAtOnceOnASurvivorWhomAnotherSystemHasMergedById() {
        admit("BYID-A", "BYID-B", "BYID-Z");
        mergeDirectly("BYID-A", "BYID-B");

        assertFailedAtOnce(send(merge("BYID-Z", "BYID-A")), "Provenance/");

        assertNotMerged("BYID-Z", "BYID-A");
    }

    /**
     * A known gap, not something that we want. If only the contained resource refers to the retired patient, the server
     * does not know of the reference, reports success and leaves it behind. If this test fails after an upgrade, that
     * is good news too.
     */
    @Test
    void leavesAReferenceBehindThatOnlyAContainedResourceHas() {
        admit("LEFT-A", "LEFT-B");
        String retired = idOf("LEFT-B");
        String reportId = direct.create().resource(reportWithAContainedResult(retired)).execute().getId().getIdPart();

        InboundMessage merge = send(merge("LEFT-A", "LEFT-B"));

        assertThat(merge.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(merge.issues()).isEmpty();
        assertThat(patientOf("V-LEFT-B")).isEqualTo(idOf("LEFT-A"));
        var result = (Observation) read(DiagnosticReport.class, reportId).getContained().getFirst();
        assertThat(result.getSubject().getReference()).isEqualTo("Patient/" + retired);
    }

    /** So an ID of digits only cannot come from another system, and is safe to show. */
    @Test
    void letsNobodyElseChooseAnIdOfDigitsOnly() {
        var patient = new Patient();
        patient.setId("Patient/4711");

        assertThatExceptionOfType(InvalidRequestException.class)
                .isThrownBy(() -> direct.update().resource(patient).execute())
                .withMessageContaining("HAPI-0960");
    }

    /** An earlier attempt had been given up on after a timeout, and finishes just before the next one is sent. */
    @Test
    void recognizesAMergeThatWasDoneSinceThePatientsWereRead() {
        admit("SINCE-A", "SINCE-B");
        var first = new AtomicBoolean(true);
        var earlierAttempt = new IClientInterceptor() {
            @Override
            public void interceptRequest(IHttpRequest request) {
                if (FhirRequests.isWrite(request) && first.getAndSet(false)) {
                    mergeDirectly("SINCE-A", "SINCE-B");
                }
            }

            @Override
            public void interceptResponse(IHttpResponse response) {
                // Nothing to do.
            }
        };
        fhirClient.registerInterceptor(earlierAttempt);
        InboundMessage merge;
        try {
            merge = send(merge("SINCE-A", "SINCE-B"));
        } finally {
            fhirClient.unregisterInterceptor(earlierAttempt);
        }

        assertThat(merge.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(messages.findAttempts(merge.id())).hasSize(1);
        assertThat(read(idOf("SINCE-A")).getLink()).hasSize(1);
        assertThat(send(labResults("SINCE-B", "SINCE-L")).status()).isEqualTo(MessageStatus.SUCCEEDED);
    }

    /** The same, but the earlier one is still running when the next one starts. Only one of them may succeed. */
    @Test
    void mergesOnceIfTwoAttemptsRunAtTheSameTime() throws Exception {
        admit("TWICE-A", "TWICE-B");
        addResults("TWICE-B", 300);

        var earlier = CompletableFuture.runAsync(() -> mergeDirectly("TWICE-A", "TWICE-B"));
        Thread.sleep(100);
        InboundMessage merge = send(merge("TWICE-A", "TWICE-B"));
        // One of the two may be refused, and it does not matter which.
        earlier.handle((done, refused) -> done).get(30, TimeUnit.SECONDS);

        assertThat(merge.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(read(idOf("TWICE-A")).getLink()).hasSize(1);
        assertThat(search(Provenance.class, "target=Patient/" + idOf("TWICE-A"))).hasSize(1);
    }

    /** A laboratory often learns of a merge late. */
    @Test
    void usesLateMessagesOfTheRetiredNumberForTheSurvivor() {
        admit("LATE-A", "LATE-B");
        send(merge("LATE-A", "LATE-B"));
        String survivor = idOf("LATE-A");

        InboundMessage admission = send(admission("LATE-B", "LATE-3", "Maiden", BORN));
        InboundMessage result = send(labResults("LATE-B", "LATE-L"));
        InboundMessage update = send(withoutVisit(update("LATE-B", "LATE-3", "LATE-U", BORN)));

        for (InboundMessage late : List.of(admission, result, update)) {
            assertThat(late.status()).isEqualTo(MessageStatus.SUCCEEDED);
            assertWarning(late, Code.RETIRED_NUMBER, "PID-3");
            assertThat(late.issues().toString()).doesNotContain("LATE-A", "LATE-B", "Maiden");
            // "Find patient" shows the surviving record.
            assertThat(messages.findPatientKey(late.id())).contains(MRN + "|LATE-A");
        }
        assertThat(patientOf("V-LATE-3")).isEqualTo(survivor);
        assertThat(search(Observation.class, "subject=Patient/" + survivor)).hasSize(4);
        assertThat(read(survivor).getNameFirstRep().getFamily()).isEqualTo("Example");
        assertThat(ids("LATE-B")).as("nobody was created").hasSize(2);
    }

    /** The two patients share one history of each visit. */
    @Test
    void neverUndoesAVisitWithALateMessageOfTheRetiredNumber() {
        admit("NEWER-A", "NEWER-B");
        send(merge("NEWER-A", "NEWER-B"));
        send(discharge("NEWER-A", "NEWER-B", "NEWER-3"));

        InboundMessage late = send(update("NEWER-B", "NEWER-B", "NEWER-4", BORN).replace("PV1|1|I|", "PV1|1|O|"));

        assertThat(late.status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(late.issues()).extracting(MessageIssue::code)
                .containsExactlyInAnyOrder(Code.RETIRED_NUMBER, Code.SUPERSEDED);
        Encounter visit = only(Encounter.class, VISIT + "|V-NEWER-B");
        assertThat(visit.getStatus()).isEqualTo(EncounterStatus.FINISHED);
        assertThat(visit.getClass_().getCode()).isEqualTo("IMP");
    }

    /** The patient's own data are not used, so there would be nothing to approve. */
    @Test
    void checksTheBirthDateOfARetiredNumberAgainstTheSurvivorAndLetsNobodyApproveIt() {
        admit("DATE-A", "DATE-B");
        InboundMessage before = send(update("DATE-B", "DATE-B", "DATE-3", "19700715"));
        assertRejected(before, Code.AMBIGUOUS_PATIENT, "PID-7");
        send(merge("DATE-A", "DATE-B"));

        InboundMessage after = send(update("DATE-B", "DATE-B", "DATE-4", "19700715"));
        assertRejected(after, Code.AMBIGUOUS_PATIENT, "PID-7");
        assertRejected(send(labResults("DATE-B", "DATE-L").replace(BORN, "19700715")), Code.AMBIGUOUS_PATIENT, "PID-7");

        for (InboundMessage update : List.of(before, after)) {
            assertThatExceptionOfType(RestartRefusedException.class)
                    .isThrownBy(() -> approval.approve(update.id(), Actor.user("sam")))
                    .withMessageStartingWith("A merge has retired");
        }
        assertThat(read(idOf("DATE-A")).getBirthDateElement().getValueAsString()).isEqualTo("1970-05-17");
    }

    private InboundMessage send(String message) {
        return intake.receive(message.getBytes(StandardCharsets.US_ASCII));
    }

    /** One visit for each, with the same number. */
    private void admit(String... recordNumbers) {
        for (String recordNumber : recordNumbers) {
            assertThat(send(admission(recordNumber, recordNumber, "Example", BORN)).status())
                    .isEqualTo(MessageStatus.SUCCEEDED);
        }
    }

    private static void addResults(String recordNumber, int count) {
        var patient = new Reference("Patient/" + idOf(recordNumber));
        var results = new Bundle().setType(BundleType.TRANSACTION);
        for (int i = 0; i < count; i++) {
            var result = new Observation().setStatus(Observation.ObservationStatus.FINAL).setSubject(patient);
            result.getCode().setText("Example");
            results.addEntry().setResource(result).getRequest().setMethod(HTTPVerb.POST).setUrl("Observation");
        }
        direct.transaction().withBundle(results).execute();
    }

    /** A report without a patient of its own, and in it a result of this patient. */
    private static DiagnosticReport reportWithAContainedResult(String patient) {
        var result = new Observation().setStatus(Observation.ObservationStatus.FINAL)
                .setSubject(new Reference("Patient/" + patient));
        result.setId("result");
        result.getCode().setText("Example");
        var report = new DiagnosticReport().setStatus(DiagnosticReport.DiagnosticReportStatus.FINAL);
        report.getCode().setText("Example");
        report.addContained(result);
        report.addResult(new Reference("#result"));
        return report;
    }

    private static void assertRejected(InboundMessage message, Code code, String location) {
        assertThat(message.status()).isEqualTo(MessageStatus.REJECTED);
        assertThat(message.issues()).filteredOn(MessageIssue::isError).singleElement().satisfies(issue -> {
            assertThat(issue.code()).isEqualTo(code);
            assertThat(issue.location()).isEqualTo(location);
        });
    }

    private static void assertWarning(InboundMessage message, Code code, String location) {
        assertThat(message.issues()).singleElement().satisfies(issue -> {
            assertThat(issue.isError()).isFalse();
            assertThat(issue.code()).isEqualTo(code);
            assertThat(issue.location()).isEqualTo(location);
        });
    }

    private void assertFailedAtOnce(InboundMessage message, String reason) {
        assertThat(message.status()).isEqualTo(MessageStatus.FAILED);
        assertThat(messages.findAttempts(message.id())).singleElement()
                .satisfies(attempt -> assertThat(attempt.reason()).contains(reason));
    }

    private static void assertNotMerged(String survivor, String other) {
        assertThat(ids(other)).doesNotContain(idOf(survivor));
        assertThat(patientOf("V-" + other.replace("BORN-B", "BORN-2"))).isEqualTo(idOf(other));
        assertThat(read(idOf(other)).getLink()).noneMatch(link -> link.getType() == LinkType.REPLACEDBY);
    }

    private static void assertLinks(Patient patient, LinkType type, String other) {
        assertThat(patient.getLink()).filteredOn(link -> link.getType() == type).singleElement()
                .satisfies(link -> assertThat(link.getOther().getReference()).isEqualTo("Patient/" + other));
    }

    private static void mergeDirectly(String survivor, String retired) {
        var parameters = new Parameters();
        parameters.addParameter().setName("source-resource").setValue(new Reference("Patient/" + idOf(retired)));
        parameters.addParameter().setName("target-resource").setValue(new Reference("Patient/" + idOf(survivor)));
        direct.operation().onType(Patient.class).named("$hapi.fhir.merge").withParameters(parameters).execute();
    }

    /** The patient who has this number as the current one. */
    private static String idOf(String recordNumber) {
        return search(Patient.class, "identifier=" + MRN + "|" + recordNumber).stream()
                .filter(patient -> patient.getIdentifier().stream().anyMatch(identifier ->
                        identifier.getValue().equals(recordNumber) && identifier.getUse() != IdentifierUse.OLD))
                .findFirst().orElseThrow().getIdElement().getIdPart();
    }

    private static List<String> ids(String recordNumber) {
        return search(Patient.class, "identifier=" + MRN + "|" + recordNumber).stream()
                .map(patient -> patient.getIdElement().getIdPart()).toList();
    }

    private static String patientOf(String visitNumber) {
        return only(Encounter.class, VISIT + "|" + visitNumber).getSubject().getReferenceElement().getIdPart();
    }

    private static Patient read(String id) {
        return read(Patient.class, id);
    }

    private static <T extends Resource> T read(Class<T> type, String id) {
        return direct.read().resource(type).withId(id).execute();
    }

    private static <T extends Resource> T only(Class<T> type, String identifier) {
        List<T> found = search(type, "identifier=" + identifier);
        assertThat(found).hasSize(1);
        return found.getFirst();
    }

    private static <T extends Resource> List<T> search(Class<T> type, String parameters) {
        Bundle results = direct.search()
                .byUrl(type.getSimpleName() + "?" + parameters)
                .cacheControl(new CacheControlDirective().setNoCache(true))
                .returnBundle(Bundle.class)
                .execute();
        return results.getEntry().stream().map(entry -> type.cast(entry.getResource())).toList();
    }

    private static String merge(String survivor, String retired) {
        return merge(survivor, retired, survivor + "-" + retired, BORN);
    }

    private static String merge(String survivor, String retired, String controlId, String birthDate) {
        return fixture("adt-a40-merge.hl7")
                .replace("MSG00010", controlId)
                .replace("12345^^^", survivor + "^^^")
                .replace("67890^^^", retired + "^^^")
                .replace(BORN, birthDate);
    }

    /** @param name of the message, and with a V before it of the visit */
    private static String admission(String recordNumber, String name, String familyName, String birthDate) {
        return fixture("adt-a01-admission.hl7")
                .replace("MSG00001", name)
                .replace("12345^^^", recordNumber + "^^^")
                .replace("V9001^^^", "V-" + name + "^^^")
                .replace("Example^Ada", familyName + "^Ada")
                .replace(BORN, birthDate);
    }

    /** An update of a visit, recorded at the same time as the admission. */
    private static String update(String recordNumber, String visit, String controlId, String birthDate) {
        return admission(recordNumber, visit, "Updated", birthDate)
                .replace("|" + visit + "|P|", "|" + controlId + "|P|")
                .replace("ADT^A01^ADT_A01", "ADT^A08^ADT_A01");
    }

    /** HL7 requires the segment and a class in any case. N means that there is no visit. */
    private static String withoutVisit(String update) {
        return update.replaceFirst("PV1[^\r]*\r", "PV1|1|N\r");
    }

    /** Recorded eight hours after the admission. */
    private static String discharge(String recordNumber, String visit, String controlId) {
        return fixture("adt-a03-discharge.hl7")
                .replace("MSG00004", controlId)
                .replace("12345^^^", recordNumber + "^^^")
                .replace("V9001^^^", "V-" + visit + "^^^");
    }

    /** Without a visit, which is not what these tests are about. */
    private static String labResults(String recordNumber, String order) {
        return fixture("oru-r01-electrolytes.hl7")
                .replace("LAB00001", order)
                .replace("L26-1001", order)
                .replace("12345^^^", recordNumber + "^^^")
                .replace("V9001^^^HOSP_A^VN", "");
    }

    private static String fixture(String name) {
        try {
            return Files.readString(ComposeFile.REPO_ROOT.resolve("fixtures/hl7").resolve(name));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
