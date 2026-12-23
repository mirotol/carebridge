package io.github.mirotol.carebridge.fhir;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

import ca.uhn.fhir.rest.client.api.IGenericClient;

/** Behaviour that the real FHIR server shows rarely or never. The rest is in {@code PatientDirectoryIntegrationTest}. */
class LabReportDirectoryTest {

    private final List<String> searchesForResults = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private LabReportDirectory directory;
    /** What the server adds to the reports. */
    private String reports = "";
    private String results = "";

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String entries;
            if (path.contains("/Patient")) {
                entries = resource("Patient", "\"id\": \"p\"");
            } else if (path.contains("/Observation")) {
                searchesForResults.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                entries = results;
            } else {
                entries = reports;
            }
            byte[] body = (path.endsWith("/metadata")
                    ? "{\"resourceType\": \"CapabilityStatement\", \"fhirVersion\": \"4.0.1\"}"
                    : "{\"resourceType\": \"Bundle\", \"type\": \"searchset\", \"entry\": [" + entries + "]}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/fhir+json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        IGenericClient client = new FhirClientConfiguration().tolerantFhirClient(new FhirProperties(
                URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/fhir"),
                Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(30)));
        directory = new LabReportDirectory(client, new PatientDirectory(client));
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    /** HAPI refuses such codes when they are written. Another server may not. */
    @Test
    void showsCodesThatFhirDoesNotDefine() {
        reports = report("\"reference\": \"Observation/1\"") + "," + resource("Observation", """
                "id": "1", "status": "verified", "valueQuantity": {"value": 4.30, "comparator": "ad"}""");

        assertThat(onlyResult().status()).isEqualTo("verified");
        assertThat(onlyResult().value().text()).isEqualTo("ad 4.30");
        assertThat(searchesForResults).isEmpty();
    }

    /** HAPI leaves out some when a search finds very many, and does not say so. */
    @Test
    void asksForResultsThatTheServerLeftOut() {
        reports = report("\"reference\": \"Observation/1\"");
        results = resource("Observation", "\"id\": \"1\", \"status\": \"final\"");

        assertThat(onlyResult().found()).isTrue();
        assertThat(searchesForResults).singleElement().asString().contains("_id=1");
    }

    @Test
    void saysWhenAResultCannotBeFound() {
        reports = report("\"reference\": \"Observation/1\", \"display\": \"Potassium\"");

        assertThat(onlyResult().found()).isFalse();
        assertThat(onlyResult().test()).isEqualTo("Potassium");
    }

    /** Here, the same ID can belong to the result of somebody else. */
    @Test
    void doesNotLookForAResultOfAnotherServerHere() {
        reports = report("\"reference\": \"https://other.example/fhir/Observation/1\"") + ","
                + resource("Observation", "\"id\": \"1\", \"status\": \"final\"");

        assertThat(onlyResult().found()).isFalse();
        assertThat(searchesForResults).isEmpty();
    }

    @Test
    void showsAResultThatIsPartOfTheReport() {
        reports = resource("DiagnosticReport", """
                "id": "r", "contained": [{"resourceType": "Observation", "id": "1", "status": "final"}],
                "result": [{"reference": "#1"}]""");

        assertThat(onlyResult().status()).isEqualTo("final");
    }

    private LabReport.Result onlyResult() {
        List<LabReport> found = directory.findByPatient("p").orElseThrow().reports();
        assertThat(found).hasSize(1);
        assertThat(found.getFirst().results()).hasSize(1);
        return found.getFirst().results().getFirst();
    }

    private static String report(String reference) {
        return resource("DiagnosticReport", "\"id\": \"r\", \"result\": [{" + reference + "}]");
    }

    private static String resource(String type, String fields) {
        return "{\"resource\": {\"resourceType\": \"" + type + "\", " + fields + "}}";
    }
}
