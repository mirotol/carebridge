package io.github.mirotol.carebridge.fhir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.hl7.fhir.instance.model.api.IBaseBundle;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Bundle.HTTPVerb;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.DiagnosticReport.DiagnosticReportStatus;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Encounter.EncounterStatus;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Observation.ObservationStatus;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.PrimitiveType;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.api.CacheControlDirective;
import ca.uhn.fhir.rest.client.api.IClientInterceptor;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.client.api.IHttpRequest;
import ca.uhn.fhir.rest.client.api.IHttpResponse;
import io.github.mirotol.carebridge.hl7.LabMessages;
import io.github.mirotol.carebridge.mapping.LabResultsChanges;
import io.github.mirotol.carebridge.mapping.LabResultsMapper;
import io.github.mirotol.carebridge.mapping.MappedLabResults;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageIssue.Code;
import io.github.mirotol.carebridge.messaging.MessageIssue.Severity;

/**
 * Each test uses a name of its own for the patient, the visit and the order, so that they can share one
 * server. The results of an order are numbered by sub-ID.
 */
class LabResultsWriterIntegrationTest {

    private static final FhirStack STACK = new FhirStack();
    private static final FhirContext CONTEXT = FhirContext.forR4();
    private static final UcumUnits UNITS = new UcumUnits();
    private static final String MRN_SYSTEM = "https://hospital-a.example/mrn";
    private static final String VISIT_SYSTEM = "https://hospital-a.example/visit";
    private static final String ORDER_SYSTEM = "https://hospital-a.example/lab1/order";
    private static final String RESULT_SYSTEM = "https://hospital-a.example/lab1/result";

    private static final String SECTIONS = "http://terminology.hl7.org/CodeSystem/v2-0074";
    private static final String LAB_REPORT_PROFILE =
            "http://hl7.org/fhir/us/core/StructureDefinition/us-core-diagnosticreport-lab";
    private static final String LAB_RESULT_PROFILE =
            "http://hl7.org/fhir/us/core/StructureDefinition/us-core-observation-lab";
    private static final String OTHER_PROFILE = "http://example.org/StructureDefinition/a-report";

    private static IGenericClient client;
    private static LabResultsWriter writer;

    @BeforeAll
    static void start() {
        STACK.start();
        client = CONTEXT.newRestfulGenericClient(STACK.baseUrl());
        writer = writerUsing(client);
    }

    @AfterAll
    static void stop() {
        STACK.close();
    }

    @Test
    void createsAndLinksEverything() {
        Patient patient = existingPatient("new");
        Encounter visit = existingVisit("new", patient);

        assertThat(writer.write(results("new", order("new-A", result(1, "139"), result(2, "5.10")),
                order("new-B", result(1, "7"))))).isEmpty();

        DiagnosticReport first = onlyReport("new-A");
        DiagnosticReport second = onlyReport("new-B");
        assertThat(first.getStatus()).isEqualTo(DiagnosticReportStatus.FINAL);
        assertThat(first.getResult()).extracting(Reference::getReference)
                .containsExactly(referenceTo(onlyResult("new-A", 1)), referenceTo(onlyResult("new-A", 2)));
        assertThat(second.getResult()).extracting(Reference::getReference)
                .containsExactly(referenceTo(onlyResult("new-B", 1)));
        for (DiagnosticReport report : List.of(first, second)) {
            assertThat(report.getSubject().getReference()).isEqualTo(referenceTo(patient));
            assertThat(report.getEncounter().getReference()).isEqualTo(referenceTo(visit));
        }
        Observation result = onlyResult("new-A", 2);
        assertThat(result.getStatus()).isEqualTo(ObservationStatus.FINAL);
        assertThat(result.getSubject().getReference()).isEqualTo(referenceTo(patient));
        assertThat(result.getEncounter().getReference()).isEqualTo(referenceTo(visit));
    }

    @Test
    void neverChangesThePatientOrTheVisit() {
        existingVisit("readonly", existingPatient("readonly"));

        writer.write(results("readonly", order("readonly", result(1, "139"))));

        assertThat(only(Patient.class, MRN_SYSTEM, "readonly").getMeta().getVersionId()).isEqualTo("1");
        assertThat(only(Encounter.class, VISIT_SYSTEM, "readonly").getMeta().getVersionId()).isEqualTo("1");
    }

    @Test
    void changesNothingWhenTheSameResultsAreWrittenAgain() {
        existingVisit("same", existingPatient("same"));
        LabResultsChanges changes = results("same", order("same", result(1, "139"), result(2, "5.10")));

        writer.write(changes);
        assertThat(writer.write(changes)).isEmpty();

        assertWrittenOnce("same", 2);
    }

    @Test
    void writesOnceWhenTheResponseIsLost() {
        existingVisit("lost", existingPatient("lost"));
        LabResultsChanges changes = results("lost", order("lost", result(1, "139"), result(2, "5.10")));
        var lost = new AtomicBoolean();
        LabResultsWriter unlucky = writerUsing(clientWith(new IClientInterceptor() {
            private boolean isWrite;

            @Override
            public void interceptRequest(IHttpRequest request) {
                isWrite = FhirRequests.isWrite(request);
            }

            @Override
            public void interceptResponse(IHttpResponse response) throws IOException {
                if (isWrite && lost.compareAndSet(false, true)) {
                    throw new IOException("connection lost");
                }
            }
        }));

        assertThatExceptionOfType(FhirServerException.class).isThrownBy(() -> unlucky.write(changes))
                .satisfies(e -> assertThat(e.isTemporary()).isTrue());
        assertWrittenOnce("lost", 2);

        assertThat(unlucky.write(changes)).isEmpty();
        assertWrittenOnce("lost", 2);
    }

    @Test
    void writesOnceWhenASlowAttemptIsOvertakenByTheNextOne() {
        existingVisit("slow", existingPatient("slow"));
        LabResultsChanges changes = results("slow", order("slow", result(1, "139"), result(2, "5.10")));

        assertThat(writerInterruptedBy(() -> writer.write(changes)).write(changes)).isEmpty();

        assertWrittenOnce("slow", 2);
    }

    @Test
    void writesOnceWhenSeveralWritersStartTogether() throws Exception {
        existingVisit("crowd", existingPatient("crowd"));
        LabResultsChanges changes = results("crowd", order("crowd", result(1, "139"), result(2, "5.10")));

        Callable<List<MessageIssue>> write = () -> writer.write(changes);
        try (var writers = Executors.newFixedThreadPool(4)) {
            for (var issues : writers.invokeAll(Collections.nCopies(4, write))) {
                assertThat(issues.get()).isEmpty();
            }
        }

        assertWrittenOnce("crowd", 2);
    }

    @Test
    void keepsResultsThatTheMessageDoesNotMention() {
        existingVisit("partial", existingPatient("partial"));
        writer.write(results("partial", order("partial", result(1, "139"), result(2, "5.10"))));

        assertThat(writer.write(results("partial", order("partial", result(2, "5.2", "C"), result(3, "103")))))
                .isEmpty();

        assertThat(onlyReport("partial").getResult()).extracting(Reference::getReference).containsExactly(
                referenceTo(onlyResult("partial", 1)), referenceTo(onlyResult("partial", 2)),
                referenceTo(onlyResult("partial", 3)));
        assertThat(valueOf(onlyResult("partial", 1))).isEqualTo("139");
        assertThat(onlyResult("partial", 1).getMeta().getVersionId()).isEqualTo("1");
        assertThat(valueOf(onlyResult("partial", 2))).isEqualTo("5.2");
    }

    @Test
    void keepsEveryDigit() {
        existingVisit("digits", existingPatient("digits"));

        writer.write(results("digits", order("digits", result(1, "5.10"), result(2, "5.1"))));
        assertThat(valueOf(onlyResult("digits", 1))).isEqualTo("5.10");

        // The same number, but measured more precisely.
        writer.write(results("digits", order("digits", result(2, "5.10", "C"))));
        assertThat(valueOf(onlyResult("digits", 2))).isEqualTo("5.10");
    }

    @Test
    void keepsAChangeThatSomebodyMadeAfterWeReadTheResult() {
        existingVisit("changed", existingPatient("changed"));
        writer.write(results("changed", order("changed", result(1, "139"))));

        writerInterruptedBy(() -> {
            Observation result = onlyResult("changed", 1);
            result.addNote().setText("seen by the doctor");
            client.update().resource(result).execute();
        }).write(results("changed", order("changed", result(1, "140", "C"))));

        Observation result = onlyResult("changed", 1);
        assertThat(valueOf(result)).isEqualTo("140");
        assertThat(result.getNoteFirstRep().getText()).isEqualTo("seen by the doctor");
    }

    @Test
    void neverLinksAResultOfSomebodyElseCreatedAfterWeLooked() {
        Patient patient = existingPatient("stranger");
        existingVisit("stranger", patient);
        Patient stranger = existingPatient("stranger-2");
        LabResultsChanges changes = results("stranger", order("stranger", result(1, "139")));

        writerInterruptedBy(() -> create(resultOf(stranger, "stranger", 1))).write(changes);

        String linked = onlyReport("stranger").getResultFirstRep().getReference();
        assertThat(find(Observation.class, RESULT_SYSTEM, resultId("stranger", 1)))
                .filteredOn(result -> referenceTo(result).equals(linked))
                .singleElement().satisfies(result ->
                        assertThat(result.getSubject().getReference()).isEqualTo(referenceTo(patient)));
        assertThat(writer.write(changes)).singleElement().extracting(MessageIssue::code)
                .isEqualTo(Code.AMBIGUOUS_RESULT);
    }

    @Test
    void reportsAPatientWhoIsNotThereYet() {
        LabResultsChanges changes = results("early", order("early", result(1, "139")));

        assertThatExceptionOfType(UnknownPatientException.class).isThrownBy(() -> writer.write(changes));
        assertThat(find(Patient.class, MRN_SYSTEM, "early")).isEmpty();
        assertNothingWritten("early");

        existingVisit("early", existingPatient("early"));
        assertThat(writer.write(changes)).isEmpty();
        assertWrittenOnce("early", 1);
    }

    @Test
    void refusesToChooseBetweenTwoPatients() {
        existingPatient("double");
        existingPatient("double");

        assertRefused("double", Code.AMBIGUOUS_PATIENT, "PID-3");
    }

    @Test
    void refusesAPatientWithAnotherBirthDate() {
        Patient patient = patient("birth");
        patient.getBirthDateElement().setValueAsString("1980-01-01");
        create(patient);

        assertRefused("birth", Code.AMBIGUOUS_PATIENT, "PID-7");
    }

    @Test
    void refusesAVisitOfAnotherPatient() {
        existingPatient("guest");
        existingVisit("guest", existingPatient("guest-2"));

        assertRefused("guest", Code.AMBIGUOUS_VISIT, "PV1-19");
    }

    @Test
    void refusesAReportOfAnotherPatient() {
        existingVisit("report", existingPatient("report"));
        create(reportOf(existingPatient("report-2"), "report"));

        assertThat(writer.write(results("report", order("report", result(1, "139"))))).singleElement()
                .satisfies(issue -> assertIssue(issue, Severity.ERROR, Code.AMBIGUOUS_RESULT, "OBR[1]"));
        assertThat(onlyReport("report").getMeta().getVersionId()).isEqualTo("1");
        assertThat(find(Observation.class, RESULT_SYSTEM, resultId("report", 1))).isEmpty();
    }

    @Test
    void refusesAResultOfAnotherPatientAndTheRestOfTheMessage() {
        existingVisit("result", existingPatient("result"));
        create(resultOf(existingPatient("result-2"), "result", 2));

        assertThat(writer.write(results("result", order("result", result(1, "139"), result(2, "5.10")))))
                .singleElement()
                .satisfies(issue -> assertIssue(issue, Severity.ERROR, Code.AMBIGUOUS_RESULT, "OBX[2]"));
        assertThat(onlyResult("result", 2).getMeta().getVersionId()).isEqualTo("1");
        assertNothingWritten("result");
    }

    @Test
    void refusesReportsAndResultsThatExistTwiceAndNamesThemAll() {
        Patient patient = existingPatient("twice");
        existingVisit("twice", patient);
        for (int i = 0; i < 2; i++) {
            create(reportOf(patient, "twice"));
            create(resultOf(patient, "twice", 1));
            create(resultOf(patient, "twice", 3));
        }

        assertThat(writer.write(results("twice",
                order("twice", result(1, "139"), result(2, "5.10"), result(3, "103")))))
                .allSatisfy(issue -> assertThat(issue.code()).isEqualTo(Code.AMBIGUOUS_RESULT))
                .extracting(MessageIssue::location).containsExactly("OBR[1]", "OBX[1]", "OBX[3]");
        assertThat(find(Observation.class, RESULT_SYSTEM, resultId("twice", 2))).isEmpty();
    }

    @Test
    void writesWithoutALinkWhenTheVisitIsNotKnownAndLinksItLater() {
        Patient patient = existingPatient("novisit");
        LabResultsChanges changes = results("novisit", order("novisit", result(1, "139")));

        assertThat(writer.write(changes)).singleElement()
                .satisfies(issue -> assertIssue(issue, Severity.WARNING, Code.UNKNOWN_VISIT, "PV1-19"));
        assertThat(onlyReport("novisit").hasEncounter()).isFalse();
        assertThat(onlyResult("novisit", 1).hasEncounter()).isFalse();

        Encounter visit = existingVisit("novisit", patient);
        assertThat(writer.write(changes)).isEmpty();
        assertThat(onlyReport("novisit").getEncounter().getReference()).isEqualTo(referenceTo(visit));
        assertThat(onlyResult("novisit", 1).getEncounter().getReference()).isEqualTo(referenceTo(visit));
    }

    @Test
    void writesWithoutALinkWhenSeveralVisitsHaveTheNumber() {
        Patient patient = existingPatient("visits");
        existingVisit("visits", patient);
        existingVisit("visits", patient);

        assertThat(writer.write(results("visits", order("visits", result(1, "139"))))).singleElement()
                .satisfies(issue -> assertIssue(issue, Severity.WARNING, Code.AMBIGUOUS_VISIT, "PV1-19"));
        assertThat(onlyReport("visits").hasEncounter()).isFalse();
    }

    @Test
    void writesHundredsOfResultsWithFewRequests() {
        existingVisit("many", existingPatient("many"));
        var requests = new AtomicInteger();
        LabResultsWriter counted = writerUsing(clientWith(
                new BeforeEachRequest(request -> requests.incrementAndGet())));
        Function<String, LabResultsChanges> changes = value -> results("many", orderWithStatus("P", "many",
                IntStream.rangeClosed(1, 250).mapToObj(i -> result(i, value, "P")).toArray(String[]::new)));

        assertThat(counted.write(changes.apply("5.10"))).isEmpty();
        // The patient, the visit, the report, twice up to 200 results, and the transaction.
        assertThat(requests).hasValue(6);
        assertThat(onlyReport("many").getResult()).hasSize(250).doesNotHaveDuplicates();

        // All of them are found again, or there would be more.
        assertThat(counted.write(changes.apply("5.20"))).isEmpty();
        assertThat(requests).hasValue(12);
        assertThat(onlyReport("many").getMeta().getVersionId()).isEqualTo("1");
        assertThat(Stream.of(1, 200, 201, 250).map(i -> valueOf(onlyResult("many", i)))).containsOnly("5.20");

        // Only one is mentioned, but the status of the report depends on the other 249 too.
        assertThat(counted.write(results("many", order("many", result(250, "5.20"))))).singleElement()
                .satisfies(issue -> assertIssue(issue, Severity.WARNING, Code.CONFLICTING_STATUS, "OBR[1]-25"));
        assertThat(requests).hasValue(19);
        assertThat(onlyReport("many").getStatus()).isEqualTo(DiagnosticReportStatus.PARTIAL);
    }

    /** With two resources for each identifier, one search has more results than the server puts on a page. */
    @Test
    void readsEveryPage() {
        Patient patient = existingPatient("pages");
        existingVisit("pages", patient);
        var transaction = new Bundle().setType(Bundle.BundleType.TRANSACTION);
        for (int i = 0; i < 300; i++) {
            transaction.addEntry().setResource(resultOf(patient, "pages", i / 2 + 1))
                    .getRequest().setMethod(HTTPVerb.POST).setUrl("Observation");
        }
        client.transaction().withBundle(transaction).execute();

        assertThat(writer.write(results("pages", order("pages",
                IntStream.rangeClosed(1, 150).mapToObj(i -> result(i, "5")).toArray(String[]::new)))))
                .hasSize(150)
                .allSatisfy(issue -> assertThat(issue.code()).isEqualTo(Code.AMBIGUOUS_RESULT));
    }

    @Test
    void correctsAResultAndKeepsTheOldValueInTheHistory() {
        existingVisit("fix", existingPatient("fix"));
        writer.write(results("fix", order("fix", result(1, "139"), result(2, "5.30"))));

        // OBR-25 may still say F.
        LabResultsChanges correction = results("fix", order("fix", result(2, "4.30", "C")));
        assertThat(writer.write(correction)).isEmpty();

        assertThat(historyOf(onlyResult("fix", 2))).containsExactly("final 5.30", "corrected 4.30");
        assertThat(historyOf(onlyResult("fix", 1))).containsExactly("final 139");
        assertReport("fix", DiagnosticReportStatus.CORRECTED, 2);
        assertThat(onlyReport("fix").getResult()).hasSize(2);

        assertThat(writer.write(correction)).isEmpty();
        assertThat(writer.write(results("fix", order("fix", result(1, "139"), result(2, "4.30"))))).isEmpty();
        assertThat(historyOf(onlyResult("fix", 2))).hasSize(2);
        assertReport("fix", DiagnosticReportStatus.CORRECTED, 2);

        assertThat(writer.write(results("fix", orderWithStatus("C", "fix", result(2, "4.10", "C"))))).isEmpty();
        assertThat(historyOf(onlyResult("fix", 2)))
                .containsExactly("final 5.30", "corrected 4.30", "corrected 4.10");
    }

    @Test
    void correctsOnceWhenTheSameCorrectionIsWrittenByTwo() {
        existingVisit("fix2", existingPatient("fix2"));
        writer.write(results("fix2", order("fix2", result(1, "5.30"))));
        LabResultsChanges correction = results("fix2", order("fix2", result(1, "4.30", "C")));

        assertThat(writerInterruptedBy(() -> writer.write(correction)).write(correction)).isEmpty();

        assertThat(historyOf(onlyResult("fix2", 1))).containsExactly("final 5.30", "corrected 4.30");
        assertReport("fix2", DiagnosticReportStatus.CORRECTED, 2);
    }

    @Test
    void correctsWhatAnotherWriterHasCorrectedAMomentAgo() {
        existingVisit("race", existingPatient("race"));
        writer.write(results("race", order("race", result(1, "5.30"))));

        writerInterruptedBy(() -> writer.write(results("race", order("race", result(1, "4.50", "C")))))
                .write(results("race", order("race", result(1, "4.30", "C"))));

        assertThat(historyOf(onlyResult("race", 1)))
                .containsExactly("final 5.30", "corrected 4.50", "corrected 4.30");
        assertReport("race", DiagnosticReportStatus.CORRECTED, 2);
    }

    /** The first look allows the change. The second one, after the conflict, must not. */
    @Test
    void looksAtTheRulesAgainIfSomebodyReleasesTheResultInTheMeantime() {
        existingVisit("late", existingPatient("late"));
        writer.write(results("late", orderWithStatus("P", "late", result(1, "5.10", "P"))));

        List<MessageIssue> issues = writerInterruptedBy(
                () -> writer.write(results("late", order("late", result(1, "5.30")))))
                .write(results("late", orderWithStatus("P", "late", result(1, "5.20", "P"))));

        assertThat(issues).singleElement()
                .satisfies(issue -> assertIssue(issue, Severity.ERROR, Code.CONFLICTING_RESULT, "OBX[1]-11"));
        assertThat(historyOf(onlyResult("late", 1))).containsExactly("preliminary 5.10", "final 5.30");
        assertReport("late", DiagnosticReportStatus.FINAL, 2);
    }

    @Test
    void refusesToChangeAFinalResultSilentlyAndWritesNothing() {
        existingVisit("silent", existingPatient("silent"));
        writer.write(results("silent", order("silent", result(1, "139"), result(2, "5.30"))));

        assertThat(writer.write(results("silent", order("silent",
                result(1, "140"), result(2, "5.30", "P"), result(3, "103"), withoutValue(4, "D")))))
                .allSatisfy(issue -> assertThat(issue.severity()).isEqualTo(Severity.ERROR))
                .allSatisfy(issue -> assertThat(issue.code()).isEqualTo(Code.CONFLICTING_RESULT))
                .extracting(MessageIssue::location).containsExactly("OBX[1]-11", "OBX[2]-11");

        assertWrittenOnce("silent", 2);
        assertThat(find(Observation.class, RESULT_SYSTEM, resultId("silent", 3))).isEmpty();
    }

    @Test
    void withdrawsAResultAndAcceptsAReplacement() {
        existingVisit("wrong", existingPatient("wrong"));
        writer.write(results("wrong", order("wrong", result(1, "139"), result(2, "5.30"))));

        assertThat(writer.write(results("wrong", order("wrong", withoutValue(2, "W"))))).isEmpty();
        assertThat(historyOf(onlyResult("wrong", 2))).containsExactly("final 5.30", "entered-in-error 5.30");
        assertReport("wrong", DiagnosticReportStatus.CORRECTED, 2);

        assertThat(writer.write(results("wrong", order("wrong", result(2, "4.30"))))).isEmpty();
        assertThat(historyOf(onlyResult("wrong", 2)))
                .containsExactly("final 5.30", "entered-in-error 5.30", "corrected 4.30");
        assertReport("wrong", DiagnosticReportStatus.CORRECTED, 2);
    }

    @Test
    void withdrawsTheReportWithItsLastResultAndBringsItBack() {
        existingVisit("gone", existingPatient("gone"));
        writer.write(results("gone", order("gone", result(1, "139"), result(2, "5.30"))));

        writer.write(results("gone", order("gone", withoutValue(1, "W"))));
        assertReport("gone", DiagnosticReportStatus.CORRECTED, 2);
        // This message does not mention the first one.
        writer.write(results("gone", order("gone", withoutValue(2, "D"))));
        assertReport("gone", DiagnosticReportStatus.ENTEREDINERROR, 3);

        writer.write(results("gone", order("gone", result(2, "4.30"))));
        assertReport("gone", DiagnosticReportStatus.CORRECTED, 4);
        assertThat(onlyResult("gone", 1).getStatus()).isEqualTo(ObservationStatus.ENTEREDINERROR);
        assertThat(onlyResult("gone", 2).getStatus()).isEqualTo(ObservationStatus.CORRECTED);
    }

    @Test
    void createsNothingToWithdrawItAgain() {
        existingVisit("never", existingPatient("never"));

        assertThat(writer.write(results("never", order("never", withoutValue(1, "W"))))).singleElement()
                .satisfies(issue -> assertIssue(issue, Severity.WARNING, Code.UNKNOWN_RESULT, "OBX[1]-11"));
        assertNothingWritten("never");

        assertThat(writer.write(results("never", order("never", withoutValue(1, "D"), result(2, "5.30")))))
                .extracting(MessageIssue::code).containsExactly(Code.UNKNOWN_RESULT);
        assertThat(find(Observation.class, RESULT_SYSTEM, resultId("never", 1))).isEmpty();
        assertThat(onlyReport("never").getResult()).singleElement()
                .extracting(Reference::getReference).isEqualTo(referenceTo(onlyResult("never", 2)));
        assertReport("never", DiagnosticReportStatus.FINAL, 1);
    }

    @Test
    void writesACorrectionWhoseOriginalNeverCame() {
        existingVisit("lonely", existingPatient("lonely"));

        assertThat(writer.write(results("lonely", orderWithStatus("C", "lonely", result(1, "4.30", "C")))))
                .singleElement()
                .satisfies(issue -> assertIssue(issue, Severity.WARNING, Code.UNKNOWN_RESULT, "OBX[1]-11"));

        assertThat(historyOf(onlyResult("lonely", 1))).containsExactly("corrected 4.30");
        assertReport("lonely", DiagnosticReportStatus.CORRECTED, 1);
    }

    @Test
    void addsResultsToAFinalReport() {
        existingVisit("more", existingPatient("more"));
        writer.write(results("more", order("more", result(1, "139"))));
        LabResultsChanges second = results("more", order("more", result(1, "139"), result(2, "5.30")));

        assertThat(writer.write(second)).isEmpty();
        assertThat(writer.write(second)).isEmpty();

        assertReport("more", DiagnosticReportStatus.APPENDED, 2);
        assertThat(onlyReport("more").getResult()).hasSize(2);
        assertThat(historyOf(onlyResult("more", 1))).containsExactly("final 139");
    }

    @Test
    void finishesAReportWhenItsLastResultIsFinal() {
        existingVisit("finish", existingPatient("finish"));

        assertThat(writer.write(results("finish", order("finish", result(1, "139"), result(2, "5.10", "P")))))
                .singleElement()
                .satisfies(issue -> assertIssue(issue, Severity.WARNING, Code.CONFLICTING_STATUS, "OBR[1]-25"));
        assertReport("finish", DiagnosticReportStatus.PARTIAL, 1);

        assertThat(writer.write(results("finish", order("finish", result(2, "5.30"))))).isEmpty();
        assertReport("finish", DiagnosticReportStatus.FINAL, 2);
        assertThat(historyOf(onlyResult("finish", 2))).containsExactly("preliminary 5.10", "final 5.30");
    }

    @Test
    void cancelsAResultAndAcceptsOneAfterAll() {
        existingVisit("cancel", existingPatient("cancel"));
        writer.write(results("cancel", orderWithStatus("P", "cancel", result(1, "5.10", "P"))));

        LabResultsChanges cancellation = results("cancel", orderWithStatus("X", "cancel", withoutValue(1, "X")));
        for (int i = 0; i < 2; i++) {
            assertThat(writer.write(cancellation)).isEmpty();
            assertThat(onlyResult("cancel", 1).getMeta().getVersionId()).isEqualTo("2");
        }
        // US Core wants a reason if there is no value, and FHIR allows one only then.
        assertThat(onlyResult("cancel", 1).getDataAbsentReason().getCodingFirstRep().getCode()).isEqualTo("unknown");
        assertThat(claimsOf(onlyResult("cancel", 1))).containsExactly(LAB_RESULT_PROFILE);
        assertReport("cancel", DiagnosticReportStatus.CANCELLED, 2);
        assertThat(writer.write(results("cancel", order("cancel", result(1, "5.30"))))).isEmpty();

        assertThat(historyOf(onlyResult("cancel", 1))).containsExactly("preliminary 5.10", "cancelled", "final 5.30");
        assertReport("cancel", DiagnosticReportStatus.FINAL, 3);
        assertThat(onlyResult("cancel", 1).hasDataAbsentReason()).isFalse();
        assertThat(claimsOf(onlyResult("cancel", 1))).containsExactly(LAB_RESULT_PROFILE);
    }

    @Test
    void claimsUsCoreForWhatFollowsIt() {
        existingVisit("claim", existingPatient("claim"));

        assertThat(writer.write(results("claim", order("claim", result(1, "139"))))).isEmpty();

        assertThat(claimsOf(onlyReport("claim"))).containsExactly(LAB_REPORT_PROFILE);
        assertThat(sectionsOf(onlyReport("claim"))).containsExactly("CH", "LAB");
        assertThat(claimsOf(onlyResult("claim", 1))).containsExactly(LAB_RESULT_PROFILE);
    }

    /** US Core demands the time of a final report, and base FHIR does not. */
    @Test
    void writesAReportThatBreaksOnlyUsCoreWithoutTheClaim() {
        existingVisit("only", existingPatient("only"));
        String complete = order("only", result(1, "139"));
        LabResultsChanges incomplete = results("only", complete.replace("20261219104000", ""));

        assertThat(writer.write(incomplete)).singleElement().satisfies(issue -> {
            assertIssue(issue, Severity.WARNING, Code.PROFILE_NOT_MET, "OBR[1]");
            assertThat(issue.description()).contains("US Core", "at DiagnosticReport").doesNotContain("only");
        });
        assertReport("only", DiagnosticReportStatus.FINAL, 1);
        assertThat(claimsOf(onlyReport("only"))).isEmpty();
        // The result has nothing to do with it.
        assertThat(claimsOf(onlyResult("only", 1))).containsExactly(LAB_RESULT_PROFILE);

        // Nothing is written, so there is nothing to say about it.
        assertThat(writer.write(incomplete)).isEmpty();
        assertReport("only", DiagnosticReportStatus.FINAL, 1);
    }

    /** FHIR servers may keep parts of meta on an update. This one replaces the profiles, which we rely on. */
    @Test
    void takesBackAClaimAndKeepsThatOfSomebodyElse() {
        existingVisit("back", existingPatient("back"));
        String complete = order("back", result(1, "139"));
        writer.write(results("back", complete));
        DiagnosticReport claimed = onlyReport("back");
        claimed.getMeta().addProfile(OTHER_PROFILE).addTag("http://example.org/tags", "ours", null);
        client.update().resource(claimed).execute();

        assertThat(writer.write(results("back", complete.replace("20261219104000", "\"\"")))).singleElement()
                .satisfies(issue -> assertIssue(issue, Severity.WARNING, Code.PROFILE_NOT_MET, "OBR[1]"));
        assertThat(claimsOf(onlyReport("back"))).containsExactly(OTHER_PROFILE);
        assertThat(onlyReport("back").getMeta().getTag()).hasSize(1);
        assertReport("back", DiagnosticReportStatus.FINAL, 3);

        assertThat(writer.write(results("back", complete))).isEmpty();
        assertThat(claimsOf(onlyReport("back"))).containsExactlyInAnyOrder(OTHER_PROFILE, LAB_REPORT_PROFILE);
        // The server sorts the claims, which must not look like a change.
        assertThat(writer.write(results("back", complete))).isEmpty();
        assertReport("back", DiagnosticReportStatus.FINAL, 4);
    }

    /** As CareBridge wrote them before it knew US Core. */
    @Test
    void addsWhatIsMissingToAReportFromBefore() {
        existingVisit("before", existingPatient("before"));
        LabResultsChanges changes = results("before", order("before", result(1, "139")));
        writer.write(changes);
        DiagnosticReport report = onlyReport("before");
        report.getCategory().removeIf(category -> category.hasCoding(SECTIONS, "LAB"));
        Observation result = onlyResult("before", 1);
        for (Resource old : List.of(report, result)) {
            old.getMeta().setProfile(null);
            client.update().resource(old).execute();
        }
        assertThat(sectionsOf(onlyReport("before"))).containsExactly("CH");
        assertThat(claimsOf(onlyReport("before"))).isEmpty();

        for (int i = 0; i < 2; i++) {
            assertThat(writer.write(changes)).isEmpty();

            assertReport("before", DiagnosticReportStatus.FINAL, 3);
            assertThat(sectionsOf(onlyReport("before"))).containsExactly("CH", "LAB");
            assertThat(claimsOf(onlyReport("before"))).containsExactly(LAB_REPORT_PROFILE);
            // The message changes nothing about the result, so it stays as it was.
            assertThat(onlyResult("before", 1).getMeta().getVersionId()).isEqualTo("2");
        }

        assertThat(writer.write(results("before", order("before", result(1, "140", "C"))))).isEmpty();
        assertThat(claimsOf(onlyResult("before", 1))).containsExactly(LAB_RESULT_PROFILE);
    }

    @Test
    void claimsNothingForAReportFromAnotherService() {
        existingVisit("xray", existingPatient("xray"));

        assertThat(writer.write(results("xray", order("xray", result(1, "139")).replace("|CH|", "|RAD|")))).isEmpty();

        assertThat(sectionsOf(onlyReport("xray"))).containsExactly("RAD");
        assertThat(claimsOf(onlyReport("xray"))).isEmpty();
        assertThat(onlyResult("xray", 1).hasCategory()).isFalse();
        assertThat(claimsOf(onlyResult("xray", 1))).isEmpty();
    }

    /** What breaks base FHIR is not written, also if it breaks US Core too. */
    @Test
    void stopsAtAReportThatIsNotValidFhir() {
        existingVisit("broken", existingPatient("broken"));
        String complete = order("broken", result(1, "139"));
        writer.write(results("broken", complete));
        DiagnosticReport broken = onlyReport("broken");
        // An image needs a link. The server does not check that.
        broken.addMedia().setComment("no link");
        client.update().resource(broken).execute();

        assertThatExceptionOfType(InvalidResourceException.class).isThrownBy(() -> writer.write(
                results("broken", order("broken", result(1, "140", "C")).replace("20261219104000", "\"\""))));

        assertReport("broken", DiagnosticReportStatus.FINAL, 2);
        assertThat(historyOf(onlyResult("broken", 1))).containsExactly("final 139");
    }

    @Test
    void reportsAServerThatCannotBeReached() {
        var nobody = writerUsing(CONTEXT.newRestfulGenericClient("http://127.0.0.1:1/fhir"));

        assertThatExceptionOfType(FhirServerException.class)
                .isThrownBy(() -> nobody.write(results("secret", order("secret", result(1, "139")))))
                .withMessageNotContaining("secret")
                .satisfies(e -> assertThat(e.isTemporary()).isTrue());
    }

    private static LabResultsWriter writerUsing(IGenericClient client) {
        return new LabResultsWriter(new ResourceWriter(client, new ResourceValidator(CONTEXT)));
    }

    private static IGenericClient clientWith(IClientInterceptor interceptor) {
        IGenericClient intercepted = CONTEXT.newRestfulGenericClient(STACK.baseUrl());
        intercepted.registerInterceptor(interceptor);
        return intercepted;
    }

    /** A writer for which something else happens on the server just before its first transaction. */
    private static LabResultsWriter writerInterruptedBy(Runnable interruption) {
        var interrupted = new AtomicBoolean();
        return writerUsing(clientWith(new BeforeEachRequest(request -> {
            if (FhirRequests.isWrite(request) && interrupted.compareAndSet(false, true)) {
                interruption.run();
            }
        })));
    }

    private record BeforeEachRequest(Consumer<IHttpRequest> action) implements IClientInterceptor {

        @Override
        public void interceptRequest(IHttpRequest request) {
            action.accept(request);
        }

        @Override
        public void interceptResponse(IHttpResponse response) {
            // Nothing to do.
        }
    }

    /** A message for the patient and the visit with this name. */
    private static LabResultsChanges results(String name, String... orders) {
        MappedLabResults mapped = LabResultsMapper.map(LabMessages.read(
                "MSH|^~\\&|LAB1|HOSP_A|CAREBRIDGE|CB|20261219104500||ORU^R01^ORU_R01|LAB1|P|2.5.1\r"
                        + "PID|1||" + name + "^^^HOSP_A^MR||||19700517\r"
                        + "PV1|1|I|||||||||||||||||" + name + "^^^HOSP_A^VN\r"
                        + String.join("", orders)), UNITS::isValid);
        assertThat(mapped.issues()).isEmpty();
        return mapped.changes();
    }

    private static String order(String number, String... results) {
        return orderWithStatus("F", number, results);
    }

    private static String orderWithStatus(String status, String number, String... results) {
        return "OBR|1||" + number + "^LAB1|24326-1^Electrolytes panel^LN|||202612190905"
                + "|||||||||||||||20261219104000||CH|" + status + "\r" + String.join("", results);
    }

    private static String result(int subId, String value) {
        return result(subId, value, "F");
    }

    private static String result(int subId, String value, String status) {
        return "OBX|1|NM|2823-3^Potassium^LN|" + subId + "|" + value + "|mmol/L^^UCUM|3.50-5.10|N|||" + status + "\r";
    }

    /** Says only something about the status. */
    private static String withoutValue(int subId, String status) {
        return "OBX|1|NM|2823-3^Potassium^LN|" + subId + "|||||||" + status + "\r";
    }

    private static String resultId(String order, int subId) {
        return order + "/LN/2823-3/" + subId;
    }

    private static Patient patient(String name) {
        var patient = new Patient();
        patient.addIdentifier().setSystem(MRN_SYSTEM).setValue(name);
        patient.getBirthDateElement().setValueAsString("1970-05-17");
        return patient;
    }

    private static Patient existingPatient(String name) {
        return create(patient(name));
    }

    private static Encounter existingVisit(String name, Patient patient) {
        var visit = new Encounter().setStatus(EncounterStatus.INPROGRESS)
                .setSubject(new Reference(referenceTo(patient)));
        visit.addIdentifier().setSystem(VISIT_SYSTEM).setValue(name);
        return create(visit);
    }

    private static DiagnosticReport reportOf(Patient patient, String order) {
        var report = new DiagnosticReport().setStatus(DiagnosticReportStatus.FINAL)
                .setSubject(new Reference(referenceTo(patient)));
        report.addIdentifier().setSystem(ORDER_SYSTEM).setValue(order);
        return report;
    }

    private static Observation resultOf(Patient patient, String order, int subId) {
        var result = new Observation().setStatus(ObservationStatus.FINAL)
                .setSubject(new Reference(referenceTo(patient)));
        result.addIdentifier().setSystem(RESULT_SYSTEM).setValue(resultId(order, subId));
        return result;
    }

    @SuppressWarnings("unchecked") // the server returns what it was given
    private static <T extends Resource> T create(T resource) {
        return (T) client.create().resource(resource).execute().getResource();
    }

    private static void assertIssue(MessageIssue issue, Severity severity, Code code, String location) {
        assertThat(issue.severity()).isEqualTo(severity);
        assertThat(issue.code()).isEqualTo(code);
        assertThat(issue.location()).isEqualTo(location);
    }

    private static void assertRefused(String name, Code code, String location) {
        assertThat(writer.write(results(name, order(name, result(1, "139"))))).singleElement()
                .satisfies(issue -> assertIssue(issue, Severity.ERROR, code, location));
        assertNothingWritten(name);
    }

    private static void assertNothingWritten(String order) {
        assertThat(find(DiagnosticReport.class, ORDER_SYSTEM, order)).isEmpty();
        assertThat(find(Observation.class, RESULT_SYSTEM, resultId(order, 1))).isEmpty();
    }

    /** One report with its results, none of them changed after it was created. */
    private static void assertWrittenOnce(String order, int results) {
        var all = new ArrayList<Resource>();
        DiagnosticReport report = onlyReport(order);
        all.add(report);
        IntStream.rangeClosed(1, results).forEach(i -> all.add(onlyResult(order, i)));
        assertThat(all).extracting(resource -> resource.getMeta().getVersionId()).containsOnly("1");
        assertThat(report.getResult()).extracting(Reference::getReference).containsExactlyElementsOf(
                all.stream().skip(1).map(LabResultsWriterIntegrationTest::referenceTo).toList());
    }

    private static DiagnosticReport onlyReport(String order) {
        return only(DiagnosticReport.class, ORDER_SYSTEM, order);
    }

    private static Observation onlyResult(String order, int subId) {
        return only(Observation.class, RESULT_SYSTEM, resultId(order, subId));
    }

    /** Every version that the server has, the oldest first, such as "final 5.30". */
    private static List<String> historyOf(Observation result) {
        Bundle history = client.history().onInstance(result.getIdElement().toUnqualifiedVersionless())
                .returnBundle(Bundle.class).execute();
        return history.getEntry().stream().map(entry -> (Observation) entry.getResource())
                .sorted(Comparator.comparing(version -> Integer.valueOf(version.getMeta().getVersionId())))
                .map(version -> version.getStatus().toCode() + (version.hasValue() ? " " + valueOf(version) : ""))
                .toList();
    }

    private static void assertReport(String order, DiagnosticReportStatus status, int version) {
        DiagnosticReport report = onlyReport(order);
        assertThat(report.getStatus()).isEqualTo(status);
        assertThat(report.getMeta().getVersionId()).isEqualTo(String.valueOf(version));
    }

    private static List<String> claimsOf(Resource resource) {
        return resource.getMeta().getProfile().stream().map(PrimitiveType::getValue).toList();
    }

    private static List<String> sectionsOf(DiagnosticReport report) {
        return report.getCategory().stream().map(category -> category.getCodingFirstRep().getCode()).toList();
    }

    private static String valueOf(Observation result) {
        return result.getValueQuantity().getValue().toPlainString();
    }

    private static <T extends Resource> T only(Class<T> type, String system, String value) {
        List<T> found = find(type, system, value);
        assertThat(found).hasSize(1);
        return found.getFirst();
    }

    private static <T extends Resource> List<T> find(Class<T> type, String system, String value) {
        Bundle found = client.search().forResource(type)
                .where(Patient.IDENTIFIER.exactly().systemAndCode(system, value))
                .cacheControl(new CacheControlDirective().setNoCache(true)).returnBundle(Bundle.class).execute();
        assertThat(found.getLink(IBaseBundle.LINK_NEXT)).isNull();
        return found.getEntry().stream().map(entry -> type.cast(entry.getResource())).toList();
    }

    private static String referenceTo(Resource resource) {
        return resource.fhirType() + "/" + resource.getIdElement().getIdPart();
    }
}
