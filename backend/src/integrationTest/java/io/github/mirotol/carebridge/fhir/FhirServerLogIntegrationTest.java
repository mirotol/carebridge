package io.github.mirotol.carebridge.fhir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.EnumSet;

import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Patient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.api.CacheControlDirective;
import ca.uhn.fhir.rest.api.SearchStyleEnum;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.hl7.FieldValue;
import io.github.mirotol.carebridge.mapping.AdmissionPart;
import io.github.mirotol.carebridge.mapping.PatientMergeChanges;

/**
 * The FHIR server's own log must not learn whom CareBridge looks for. Its image writes the parameters of every search
 * to the log, so CareBridge sends the searches that hold a name or a record number in the body (see
 * {@link SearchInBody}). This makes each of those searches against the real server and reads its log.
 */
class FhirServerLogIntegrationTest {

    private static final FhirStack STACK = new FhirStack();
    private static final FhirContext CONTEXT = FhirContext.forR4();

    // Made up, and unlike anything else in the log, so that finding them there means only one thing.
    private static final String FAMILY = "Zqxlogprobe";
    private static final String RECORD_NUMBER = "LOGPROBE-MRN-4711";
    private static final String VISIT_NUMBER = "LOGPROBE-VISIT-4711";
    private static final String RETIRED_NUMBER = "LOGPROBE-OLD-4712";

    private static IGenericClient client;

    @BeforeAll
    static void start() {
        STACK.start();
        client = CONTEXT.newRestfulGenericClient(STACK.baseUrl());
    }

    @AfterAll
    static void stop() {
        STACK.close();
    }

    @Test
    void keepsNamesAndRecordNumbersOutOfTheLog() {
        var directory = new PatientDirectory(client);
        var mrn = new PatientIdentifier("https://a.example/mrn", RECORD_NUMBER);
        // Before the patient exists: the same searches again afterwards must not get this answer from a cache.
        assertThat(directory.findByFamilyName(FAMILY).patients()).isEmpty();
        assertThat(directory.findByIdentifier(mrn).patients()).isEmpty();

        // The writers look the patient up by record number and the visit by its number, first to create them and
        // then to change them.
        var writer = AdmissionWriterIntegrationTest.writerUsing(client);
        var parts = EnumSet.allOf(AdmissionPart.class);
        assertThat(writer.write(AdmissionWriterIntegrationTest.admission(
                RECORD_NUMBER, VISIT_NUMBER, FAMILY, "19700517"), parts)).isEmpty();
        assertThat(writer.write(AdmissionWriterIntegrationTest.admission(
                RECORD_NUMBER, VISIT_NUMBER, FAMILY + "a", "19700517"), parts)).isEmpty();

        // The patient search page, and finding the patient of a message, which searches by record number.
        assertThat(directory.findByFamilyName(FAMILY).patients()).hasSize(1);
        assertThat(directory.findByIdentifier(mrn).patients()).hasSize(1);

        // A merge, which names both patients by record number. The server can only do it if it finds them.
        assertThat(writer.write(AdmissionWriterIntegrationTest.admission(
                RETIRED_NUMBER, VISIT_NUMBER + "b", FAMILY, "19700517"), parts)).isEmpty();
        var merges = new PatientMergeWriter(new ResourceWriter(client, new ResourceValidator(CONTEXT)), client);
        assertThat(merges.write(new PatientMergeChanges(new AssignedIdentifier("https://a.example/mrn", RECORD_NUMBER),
                new AssignedIdentifier("https://a.example/mrn", RETIRED_NUMBER), FieldValue.of("1970-05-17"))))
                .isEmpty();

        // The log is written as each request ends. A last, ordinary search shows when it has caught up.
        String log = logAfterSearchingFor("logprobe-end-marker");
        // The searches were logged, only without their parameters.
        assertThat(log).contains("fhirtest.access", "Operation[transaction", "$hapi.fhir.merge");
        assertThat(log.toLowerCase()).doesNotContain(FAMILY.toLowerCase(), RECORD_NUMBER.toLowerCase(),
                RETIRED_NUMBER.toLowerCase(), VISIT_NUMBER.toLowerCase());
    }

    /** Shows that the test above can see a name in the log at all, and why the searches are sent as they are. */
    @Test
    void wouldFindANameInTheLogOfAnOrdinarySearch() {
        // GET [type]?..., GET [type]/_search?... and POST [type]/_search with a form.
        for (var style : SearchStyleEnum.values()) {
            String family = "Zqxordinary" + style.name().toLowerCase();
            search(family, style);
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                    assertThat(STACK.serverLog()).as("a search with %s", style).contains(family));
        }
    }

    private static String logAfterSearchingFor(String marker) {
        search(marker, SearchStyleEnum.GET);
        await().atMost(Duration.ofSeconds(10)).until(() -> STACK.serverLog().contains(marker));
        return STACK.serverLog();
    }

    private static void search(String family, SearchStyleEnum style) {
        client.search().forResource(Patient.class)
                .where(Patient.FAMILY.matches().value(family))
                .usingStyle(style)
                .cacheControl(new CacheControlDirective().setNoCache(true))
                .returnBundle(Bundle.class)
                .execute();
    }
}
