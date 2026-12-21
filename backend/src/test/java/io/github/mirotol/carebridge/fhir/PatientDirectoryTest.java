package io.github.mirotol.carebridge.fhir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.sun.net.httpserver.HttpServer;

import ca.uhn.fhir.context.FhirContext;

/** Behaviour that the real FHIR server does not show. The rest is in {@code PatientDirectoryIntegrationTest}. */
class PatientDirectoryTest {

    private static final FhirContext CONTEXT = FhirContext.forR4();
    private static final String ONE_PATIENT =
            "\"entry\": [{\"resource\": {\"resourceType\": \"Patient\", \"id\": \"a\"}}]";

    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<String> bodies = new CopyOnWriteArrayList<>();
    /** The answer to the one search in a batch, if the search failed. */
    private String failedEntry;
    private HttpServer server;
    private PatientDirectory directory;
    private int status = 200;
    private String bundle = "";

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            boolean metadata = exchange.getRequestURI().getPath().endsWith("/metadata");
            if (!metadata) {
                requests.add(exchange.getRequestURI().toString());
                bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            }
            String searchset = "{\"resourceType\": \"Bundle\", \"type\": \"searchset\"" + bundle + "}";
            // A search for a name or a record number comes as a batch, and its result is in the batch's answer.
            boolean batch = exchange.getRequestMethod().equals("POST");
            byte[] body = (metadata
                    ? "{\"resourceType\": \"CapabilityStatement\", \"fhirVersion\": \"4.0.1\"}"
                    : batch
                    ? "{\"resourceType\": \"Bundle\", \"type\": \"batch-response\", \"entry\": [" + (failedEntry != null
                            ? failedEntry
                            : "{\"resource\": " + searchset + ", \"response\": {\"status\": \"200 OK\"}}") + "]}"
                    : searchset)
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/fhir+json");
            exchange.sendResponseHeaders(metadata ? 200 : status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        directory = new PatientDirectory(CONTEXT.newRestfulGenericClient(
                "http://127.0.0.1:" + server.getAddress().getPort() + "/fhir"));
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    /** FHIR allows a server to return fewer results than we ask for. */
    @Test
    void noticesMoreResultsWhenTheServerUsesSmallerPages() {
        bundle = ", \"link\": [{\"relation\": \"next\", \"url\": \"http://fhir.example/next\"}], " + ONE_PATIENT;

        assertThat(directory.findByFamilyName("example"))
                .satisfies(found -> assertThat(found.patients()).hasSize(1))
                .satisfies(found -> assertThat(found.hasMore()).isTrue());
    }

    @Test
    void findsNoMoreWhenTheServerHasReturnedEverything() {
        bundle = ", \"link\": [{\"relation\": \"self\", \"url\": \"http://fhir.example/self\"}], " + ONE_PATIENT;

        assertThat(directory.findByFamilyName("example").hasMore()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "", " ", "a b", "a/b", "../Encounter/1", "a?_count=1", "a&b", "a#b", "a,b", "a|b", "a%2Fb",
            "a_b", "a\n", "\u00e4",
            "12345678901234567890123456789012345678901234567890123456789012345"})
    void neverSendsAnInvalidIdToTheServer(String id) {
        bundle = ", " + ONE_PATIENT;

        assertThat(directory.find(id)).isEmpty();
        assertThat(requests).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "1000", "73ce888a-1c46-3680-1655-5a982efc222d", "A.b-C",
            "1234567890123456789012345678901234567890123456789012345678901234"})
    void asksForAValidId(String id) {
        assertThat(directory.find(id)).isEmpty();
        assertThat(requests).singleElement().asString().startsWith("/fhir/Patient?_id=" + id + "&");
    }

    /** A wrong server address also answers 404. That does not mean that the patient does not exist. */
    @Test
    void doesNotMistakeAServerProblemForAnUnknownPatient() {
        status = 404;

        assertThatExceptionOfType(FhirServerException.class).isThrownBy(() -> directory.find("a"));
    }

    /** The FHIR server would otherwise write them to its log, and a proxy could too. */
    @Test
    void sendsANameOrARecordNumberInTheBodyAndNotInTheAddress() {
        directory.findByFamilyName("Zqx Example");
        directory.findByIdentifier(new PatientIdentifier("https://a.example/mrn", "MRN|7"));

        assertThat(requests).containsExactly("/fhir", "/fhir");
        assertThat(bodies.get(0)).contains("\"batch\"", "\"GET\"", "Patient?family=Zqx%20Example&_count=51");
        assertThat(bodies.get(1)).contains("Patient?identifier=https%3A%2F%2Fa.example%2Fmrn%7CMRN%5C%7C7&_count=51");
    }

    @Test
    void reportsASearchThatTheServerRefusedInTheBatch() {
        failedEntry = "{\"response\": {\"status\": \"400 Bad Request\", \"outcome\": "
                + "{\"resourceType\": \"OperationOutcome\"}}}";

        assertThatExceptionOfType(FhirServerException.class)
                .isThrownBy(() -> directory.findByFamilyName("example"))
                .withMessage("The FHIR server answered with HTTP 400")
                .satisfies(e -> assertThat(e.isTemporary()).isFalse());
    }
}
