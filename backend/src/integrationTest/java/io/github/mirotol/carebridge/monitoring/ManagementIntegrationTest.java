package io.github.mirotol.carebridge.monitoring;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import eu.rekawek.toxiproxy.Proxy;
import eu.rekawek.toxiproxy.ToxiproxyClient;

import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Patient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.toxiproxy.ToxiproxyContainer;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import io.github.mirotol.carebridge.ComposeFile;
import io.github.mirotol.carebridge.fhir.FhirStack;
import io.github.mirotol.carebridge.security.Role;
import io.github.mirotol.carebridge.security.TestLogins;
import io.github.mirotol.carebridge.security.TestSenders;

/** What a monitoring tool sees, on the port that is meant for it, while the servers behind CareBridge come and go. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "carebridge.fhir.check-interval=250ms", "spring.datasource.hikari.connection-timeout=1000"})
@AutoConfigureRestTestClient
class ManagementIntegrationTest {

    private static final int DATABASE_PORT = 8666;
    private static final int FHIR_PORT = 8667;
    private static final Duration PATIENCE = Duration.ofSeconds(30);

    private static final FhirStack FHIR = new FhirStack();
    private static final PostgreSQLContainer DATABASE = new PostgreSQLContainer(ComposeFile.image("app-db"))
            .withNetwork(FHIR.network()).withNetworkAliases("app-db");
    private static final ToxiproxyContainer TOXIPROXY =
            new ToxiproxyContainer("ghcr.io/shopify/toxiproxy:2.13.0").withNetwork(FHIR.network());

    private static Proxy database;
    private static Proxy fhirServer;

    @DynamicPropertySource
    static void servers(DynamicPropertyRegistry registry) {
        registry.add("carebridge.fhir.base-url", () -> "http://%s:%d/fhir".formatted(
                TOXIPROXY.getHost(), TOXIPROXY.getMappedPort(FHIR_PORT)));
        registry.add("spring.datasource.url", () -> "jdbc:postgresql://%s:%d/%s".formatted(
                TOXIPROXY.getHost(), TOXIPROXY.getMappedPort(DATABASE_PORT), DATABASE.getDatabaseName()));
        registry.add("spring.datasource.username", DATABASE::getUsername);
        registry.add("spring.datasource.password", DATABASE::getPassword);
    }

    @BeforeAll
    static void start() throws IOException {
        DATABASE.start();
        FHIR.start();
        TOXIPROXY.start();
        var proxies = new ToxiproxyClient(TOXIPROXY.getHost(), TOXIPROXY.getControlPort());
        database = proxies.createProxy("app-db", "0.0.0.0:" + DATABASE_PORT, "app-db:5432");
        fhirServer = proxies.createProxy("fhir", "0.0.0.0:" + FHIR_PORT, "fhir-server:8080");
    }

    @AfterAll
    static void stop() {
        TOXIPROXY.stop();
        DATABASE.stop();
        FHIR.close();
    }

    @LocalServerPort
    private int port;

    @LocalManagementPort
    private int managementPort;

    @Autowired
    private RestTestClient server;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private IGenericClient fhir;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void isReadyAsLongAsItCanStoreMessages() throws Exception {
        await("/actuator/prometheus", metrics -> metrics.body().contains("carebridge_fhir_server_reachable 1.0"));
        assertThat(health("readiness")).isEqualTo(200);

        fhirServer.disable();
        try {
            await("/actuator/prometheus", metrics -> metrics.body().contains("carebridge_fhir_server_reachable 0.0"));
            assertThat(health("readiness")).as("it still accepts messages, and writes them later").isEqualTo(200);
        } finally {
            fhirServer.enable();
        }

        database.disable();
        try {
            await("/actuator/health/readiness", answer -> answer.statusCode() == 503);
            assertThat(health("liveness")).as("a restart would not help").isEqualTo(200);
            // Reading the metrics must still work, or nobody would learn about it.
            await("/actuator/prometheus", metrics -> metrics.statusCode() == 200
                    && metrics.body().contains("carebridge_database_reachable 0.0")
                    && metrics.body().contains("carebridge_messages_overdue NaN"));
        } finally {
            database.enable();
        }
        await("/actuator/health/readiness", answer -> answer.statusCode() == 200);
        await("/actuator/prometheus", metrics -> metrics.body().contains("carebridge_database_reachable 1.0"));
    }

    /** With a login, so that the pages are really shown. Without one, the addresses never get as far as a metric. */
    @Test
    void putsNoPatientIntoTheMetrics() throws Exception {
        String admission = Files.readString(ComposeFile.REPO_ROOT.resolve("fixtures/hl7/adt-a01-admission.hl7"));
        TestSenders.sender(server, jdbc).post().uri("/api/messages/hl7")
                .contentType(MediaType.valueOf("application/hl7-v2"))
                .body(admission.getBytes(StandardCharsets.UTF_8)).exchange().expectStatus().isCreated();
        String patient = fhir.search().forResource(Patient.class).returnBundle(Bundle.class).execute()
                .getEntryFirstRep().getResource().getIdElement().getIdPart();
        String message = jdbc.sql("select id::text from inbound_message").query(String.class).single();
        RestTestClient supervisor = TestLogins.as(Role.SUPERVISOR, server, jdbc);
        for (String address : List.of("/api/patients/" + patient, "/api/patients/" + patient + "/lab-reports",
                "/api/patients?family=Example", "/api/messages/" + message + "/payload")) {
            supervisor.get().uri(address).exchange().expectStatus().isOk();
        }

        String metrics = await("/actuator/prometheus", answer -> answer.body().contains(
                "carebridge_messages_last_day{outcome=\"succeeded\",source=\"hospital-a\"} 1.0"));

        assertThat(metrics)
                .contains("uri=\"/api/patients/{id}\"")
                .contains("carebridge_source_silence_limit_seconds{source=\"hospital-a\"} 14400.0")
                .contains("carebridge_source_last_received_timestamp_seconds{source=\"hospital-a\"} 1.")
                .contains("carebridge_source_last_received_timestamp_seconds{source=\"hospital-a-lab\"} NaN")
                .doesNotContain("/patients/" + patient, message, "Example", "12345^", "MSG00001", "V9001");
    }

    /** Prometheus does not complain about a rule whose metric does not exist. Such a rule is just never met. */
    @Test
    void hasEveryMetricThatAnAlertRuleNeeds() throws Exception {
        String rules = Files.readString(ComposeFile.REPO_ROOT.resolve("infra/monitoring/alerts.yaml"));
        Set<String> names = Pattern.compile("\\bcarebridge_\\w+").matcher(rules).results()
                .map(MatchResult::group).collect(Collectors.toSet());
        String metrics = get(managementPort, "/actuator/prometheus").body();

        assertThat(names).hasSizeGreaterThan(5)
                .allSatisfy(name -> assertThat(metrics).containsPattern("(?m)^" + name + "[ {]"));
    }

    /** Some show the settings or the memory. */
    @ParameterizedTest
    @ValueSource(strings = {"/actuator/env", "/actuator/beans", "/actuator/heapdump", "/actuator/loggers",
            "/actuator/metrics", "/actuator/threaddump", "/actuator", "/api/messages", "/api/overview", "/messages"})
    void answersNothingElseOnThatPort(String path) throws Exception {
        assertThat(get(managementPort, path).statusCode()).isIn(401, 404);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/actuator/health", "/actuator/health/readiness", "/actuator/prometheus"})
    void showsNothingOfItOnThePortForPeople(String path) throws Exception {
        assertThat(get(port, path).statusCode()).isEqualTo(401);
    }

    private int health(String group) throws Exception {
        return get(managementPort, "/actuator/health/" + group).statusCode();
    }

    private String await(String path, Predicate<HttpResponse<String>> expected) throws Exception {
        long end = System.nanoTime() + PATIENCE.toNanos();
        HttpResponse<String> answer = get(managementPort, path);
        while (!expected.test(answer)) {
            assertThat(System.nanoTime()).as("%s answered %d: %s", path, answer.statusCode(), answer.body())
                    .isLessThan(end);
            Thread.sleep(200);
            answer = get(managementPort, path);
        }
        return answer.body();
    }

    private HttpResponse<String> get(int onPort, String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + onPort + path)).build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
