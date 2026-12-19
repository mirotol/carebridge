package io.github.mirotol.carebridge.fhir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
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
                isWrite = isWrite(request);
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

        assertThat(writer.write(results("partial", order("partial", result(2, "5.2"), result(3, "103"))))).isEmpty();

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
        writer.write(results("digits", order("digits", result(2, "5.10"))));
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
        }).write(results("changed", order("changed", result(1, "140"))));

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
        Function<String, LabResultsChanges> changes = value -> results("many", order("many",
                IntStream.rangeClosed(1, 250).mapToObj(i -> result(i, value)).toArray(String[]::new)));

        assertThat(counted.write(changes.apply("5.10"))).isEmpty();
        // The patient, the visit, the report, twice up to 200 results, and the transaction.
        assertThat(requests).hasValue(6);
        assertThat(onlyReport("many").getResult()).hasSize(250).doesNotHaveDuplicates();

        // All of them are found again, or there would be more.
        assertThat(counted.write(changes.apply("5.20"))).isEmpty();
        assertThat(requests).hasValue(12);
        assertThat(onlyReport("many").getMeta().getVersionId()).isEqualTo("1");
        assertThat(Stream.of(1, 200, 201, 250).map(i -> valueOf(onlyResult("many", i)))).containsOnly("5.20");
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
            if (isWrite(request) && interrupted.compareAndSet(false, true)) {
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

    /** A search for many identifiers is a POST as well. */
    private static boolean isWrite(IHttpRequest request) {
        return request.getHttpVerbName().equals("POST") && !request.getUri().contains("_search");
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
        return "OBR|1||" + number + "^LAB1|24326-1^Electrolytes panel^LN|||202612190905"
                + "|||||||||||||||20261219104000||CH|F\r" + String.join("", results);
    }

    private static String result(int subId, String value) {
        return "OBX|1|NM|2823-3^Potassium^LN|" + subId + "|" + value + "|mmol/L^^UCUM|3.50-5.10|N|||F\r";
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
