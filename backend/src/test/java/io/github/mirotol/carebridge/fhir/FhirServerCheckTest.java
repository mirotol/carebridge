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

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import ca.uhn.fhir.context.FhirContext;

class FhirServerCheckTest {

    private static final FhirContext CONTEXT = FhirContext.forR4();
    private static final String OUTCOME = "{\"resourceType\": \"OperationOutcome\"}";

    private final List<String> requests = new CopyOnWriteArrayList<>();
    private int status = 404;
    private String contentType = "application/fhir+json";
    private String body = OUTCOME;
    private HttpServer server;
    private FhirServerCheck check;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            boolean metadata = exchange.getRequestURI().getPath().endsWith("/metadata");
            if (!metadata) {
                requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath());
            }
            byte[] answer = (metadata
                    ? "{\"resourceType\": \"CapabilityStatement\", \"fhirVersion\": \"4.0.1\"}" : body)
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", metadata ? "application/fhir+json" : contentType);
            exchange.sendResponseHeaders(metadata ? 200 : status, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        server.start();
        check = new FhirServerCheck(new FhirClientConfiguration().fhirClient(CONTEXT, new FhirProperties(
                URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/fhir"),
                Duration.ofSeconds(2), Duration.ofSeconds(2), Duration.ofSeconds(30))));
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void knowsNothingBeforeTheFirstCheck() {
        assertThat(check.state()).isEqualTo(new FhirServerState(null, null));
    }

    /** With 401 or 403 the server is there, but CareBridge cannot write anything to it. */
    @ParameterizedTest
    @CsvSource({"404, true", "410, true", "401, false", "403, false", "429, false", "500, false", "503, false"})
    void asksForAPatientWhoDoesNotExist(int answer, boolean reachable) {
        status = answer;

        check.check();

        assertThat(check.state().reachable()).isEqualTo(reachable);
        assertThat(requests).containsExactly("GET /fhir/Patient/carebridge-check");
    }

    @Test
    void doesNotTakeSomethingElseOnThePortForAFhirServer() {
        status = 200;
        contentType = "text/html";
        body = "<html>Welcome</html>";

        check.check();

        assertThat(check.state().reachable()).isFalse();
    }

    @Test
    void remembersSinceWhenTheAnswerHasBeenTheSame() {
        check.check();
        FhirServerState first = check.state();
        check.check();
        assertThat(check.state()).isEqualTo(first);

        server.stop(0);
        check.check();
        FhirServerState down = check.state();
        assertThat(down.reachable()).isFalse();
        assertThat(down.since()).isAfterOrEqualTo(first.since());
        check.check();
        assertThat(check.state()).isEqualTo(down);
    }
}
