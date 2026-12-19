package io.github.mirotol.carebridge.fhir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import ca.uhn.fhir.context.FhirContext;

/** Uses a real HTTP server, because what matters is how the HAPI client reports each failure. */
class FhirServerExceptionTest {

    private static final FhirContext CONTEXT = FhirContext.forR4();
    private static final String SECRET = "secret-family-name";

    private HttpServer server;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @ParameterizedTest
    @ValueSource(ints = {408, 409, 412, 429, 500, 502, 503, 504})
    void mayPass(int status) {
        FhirServerException failure = failureWhenAnswering(status, "<html>" + SECRET + "</html>");

        assertThat(failure.isTemporary()).isTrue();
        assertThat(failure).hasMessage("The FHIR server answered with HTTP " + status);
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 403, 404, 405, 410, 413, 422, 501})
    void needsAPerson(int status) {
        FhirServerException failure = failureWhenAnswering(status, "<html>" + SECRET + "</html>");

        assertThat(failure.isTemporary()).isFalse();
        assertThat(failure).hasMessage("The FHIR server answered with HTTP " + status);
    }

    @ParameterizedTest
    @ValueSource(strings = {"<html>Down for maintenance</html>", "{\"resourceType\": \"Bundle\", \"entry\": [{"})
    void mayPassWhenASuccessfulAnswerIsUnusable(String body) {
        assertThat(failureWhenAnswering(200, body).isTemporary()).isTrue();
    }

    @Test
    void mayPassWhenTheServerIsTooSlow() {
        FhirServerException failure = failureWhen(exchange -> {
            try {
                Thread.sleep(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });

        assertThat(failure.isTemporary()).isTrue();
        assertThat(failure).hasMessage("No usable answer from the FHIR server (SocketTimeoutException)");
    }

    @Test
    void mayPassWhenTheConnectionBreaks() {
        assertThat(failureWhen(exchange -> exchange.close()).isTemporary()).isTrue();
    }

    @Test
    void mayPassWhenNobodyAnswers() {
        server.stop(0);

        FhirServerException failure = searchFailure();

        assertThat(failure.isTemporary()).isTrue();
        assertThat(failure).hasMessageStartingWith("No usable answer from the FHIR server (");
        assertThat(failure).hasMessageNotContaining(SECRET);
    }

    private FhirServerException failureWhenAnswering(int status, String body) {
        return failureWhen(exchange -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type",
                    body.startsWith("{") ? "application/fhir+json" : "text/html");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
    }

    private FhirServerException failureWhen(HttpHandler handler) {
        server.createContext("/", handler);
        return searchFailure();
    }

    private FhirServerException searchFailure() {
        var factory = CONTEXT.getRestfulClientFactory();
        factory.setSocketTimeout(500);
        var patients = new PatientDirectory(
                factory.newGenericClient("http://127.0.0.1:" + server.getAddress().getPort() + "/fhir"));
        return catchThrowableOfType(FhirServerException.class, () -> patients.findByFamilyName(SECRET));
    }
}
