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
            }
            byte[] body = (metadata
                    ? "{\"resourceType\": \"CapabilityStatement\", \"fhirVersion\": \"4.0.1\"}"
                    : "{\"resourceType\": \"Bundle\", \"type\": \"searchset\"" + bundle + "}")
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
}
