package io.github.mirotol.carebridge.ingestion;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Patient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.toxiproxy.ToxiproxyContainer;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.api.CacheControlDirective;
import ca.uhn.hl7v2.DefaultHapiContext;
import ca.uhn.hl7v2.HL7Exception;
import ca.uhn.hl7v2.app.Connection;
import ca.uhn.hl7v2.model.Message;
import ca.uhn.hl7v2.util.Terser;
import ca.uhn.hl7v2.validation.impl.ValidationContextFactory;
import eu.rekawek.toxiproxy.Proxy;
import eu.rekawek.toxiproxy.ToxiproxyClient;
import io.github.mirotol.carebridge.ComposeFile;
import io.github.mirotol.carebridge.fhir.FhirStack;

/**
 * Sends messages with the MLLP client of the HL7 library, which somebody else has written. If we had
 * misunderstood the protocol, a client of our own would share the mistake.
 */
@SpringBootTest(webEnvironment = WebEnvironment.NONE, properties = "spring.datasource.hikari.connection-timeout=1000")
class MllpIntegrationTest {

    private static final int PROXY_PORT = 8666;

    /**
     * HikariCP's default pool size. Disabling the proxy breaks every open database connection, but the pool finds out
     * only when one is used: it skips its own check for a connection that was used in the last 500 ms
     * ({@code com.zaxxer.hikari.aliveBypassWindowMs}). Each broken connection fails one message and is then thrown
     * away, so there are at most this many such failures.
     */
    private static final int POOLED_CONNECTIONS = 10;
    private static final FhirStack FHIR = new FhirStack();
    private static final PostgreSQLContainer DATABASE = new PostgreSQLContainer(ComposeFile.image("app-db"))
            .withNetwork(FHIR.network()).withNetworkAliases("app-db");
    private static final ToxiproxyContainer TOXIPROXY =
            new ToxiproxyContainer("ghcr.io/shopify/toxiproxy:2.13.0").withNetwork(FHIR.network());

    private static Proxy databaseConnection;


    @DynamicPropertySource
    static void servers(DynamicPropertyRegistry registry) {
        registry.add("carebridge.fhir.base-url", FHIR::baseUrl);
        registry.add("spring.datasource.url", () -> "jdbc:postgresql://%s:%d/%s".formatted(
                TOXIPROXY.getHost(), TOXIPROXY.getMappedPort(PROXY_PORT), DATABASE.getDatabaseName()));
        registry.add("spring.datasource.username", DATABASE::getUsername);
        registry.add("spring.datasource.password", DATABASE::getPassword);
    }

    @BeforeAll
    static void start() throws IOException {
        DATABASE.start();
        FHIR.start();
        TOXIPROXY.start();
        databaseConnection = new ToxiproxyClient(TOXIPROXY.getHost(), TOXIPROXY.getControlPort())
                .createProxy("app-db", "0.0.0.0:" + PROXY_PORT, "app-db:5432");
    }

    @AfterAll
    static void stop() {
        TOXIPROXY.stop();
        DATABASE.stop();
        FHIR.close();
    }

    @Autowired
    private MllpListener listener;

    @Autowired
    private JdbcClient jdbc;

    private DefaultHapiContext hapi;
    private Connection sender;

    @BeforeEach
    void connect() throws HL7Exception {
        hapi = new DefaultHapiContext(ValidationContextFactory.noValidation());
        sender = hapi.newClient(InetAddress.getLoopbackAddress().getHostAddress(), listener.port(), false);
        sender.getInitiator().setTimeout(30, TimeUnit.SECONDS);
    }

    @AfterEach
    void disconnect() throws IOException {
        sender.close();
        hapi.close();
    }

    @Test
    void writesAnAdmissionAndItsLabResultsToTheFhirServer() throws Exception {
        String admission = admission("MLLP-1", "PATIENT-1");
        Message answer = send(admission);

        assertThat(get(answer, "/MSA-1")).isEqualTo("AA");
        assertThat(get(answer, "/MSA-2")).isEqualTo("MLLP-1");
        assertThat(get(answer, "/MSH-5")).isEqualTo("ADT1");
        assertThat(get(answer, "/MSH-9-2")).isEqualTo("A01");
        assertThat(get(answer, "/ERR-3-1")).isNull();
        assertThat(patients("PATIENT-1")).isEqualTo(1);
        assertThat(storedPayloads("MLLP-1"))
                .containsExactly(hapi.getPipeParser().parse(admission).encode());

        assertThat(get(send(labResults("MLLP-2", "PATIENT-1")), "/MSA-1")).isEqualTo("AA");
        assertThat(statuses("MLLP-2")).containsExactly("SUCCEEDED");
    }

    @Test
    void answersADischargeAndAnUpdate() throws Exception {
        send(admission("EVENTS-1", "EVENTS"));

        Message discharge = send(example("adt-a03-discharge.hl7", "EVENTS").replace("MSG00004", "EVENTS-2"));
        assertThat(get(discharge, "/MSA-1")).isEqualTo("AA");
        assertThat(get(discharge, "/MSA-2")).isEqualTo("EVENTS-2");
        assertThat(get(discharge, "/MSH-9-2")).isEqualTo("A03");
        assertThat(get(discharge, "/ERR-3-1")).isNull();

        Message update = send(example("adt-a08-new-name.hl7", "EVENTS").replace("MSG00005", "EVENTS-3"));
        assertThat(get(update, "/MSA-1")).isEqualTo("AA");
        assertThat(get(update, "/MSH-9-2")).isEqualTo("A08");
        assertThat(get(update, "/ERR-3-1")).isNull();
        assertThat(familyName("EVENTS")).isEqualTo("Married");

        Message otherPerson = send(example("adt-a08-new-name.hl7", "EVENTS").replace("MSG00005", "EVENTS-4")
                .replace("19700517", "19800101"));
        assertThat(get(otherPerson, "/MSA-1")).isEqualTo("AE");
        assertThat(get(otherPerson, "/ERR-2-1")).isEqualTo("PID");
        assertThat(get(otherPerson, "/ERR-2-3")).isEqualTo("7");
        assertThat(otherPerson.encode()).doesNotContain("Married", "1980", "|EVENTS^^^");

        Message noVisitNumber = send(example("adt-a03-discharge.hl7", "EVENTS").replace("MSG00004", "EVENTS-5")
                .replace("V-EVENTS", ""));
        assertThat(get(noVisitNumber, "/MSA-1")).isEqualTo("AE");
        assertThat(get(noVisitNumber, "/ERR-2-3")).isEqualTo("19");
    }

    /** HAPI's client keeps one connection open and waits for each answer, as a hospital system does. */
    @Test
    void handlesSeveralMessagesInOrderOnOneConnection() throws Exception {
        for (int i = 1; i <= 5; i++) {
            String name = "Name" + (char) ('A' + i);
            Message answer = send(admission("ORDER-" + i, "ORDER").replace("Example^Ada", name + "^Ada"));

            assertThat(get(answer, "/MSA-1")).isEqualTo("AA");
            assertThat(get(answer, "/MSA-2")).isEqualTo("ORDER-" + i);
            assertThat(familyName("ORDER")).isEqualTo(name);
        }
        assertThat(sender.isOpen()).isTrue();
    }

    @Test
    void answersARepeatLikeTheFirstMessage() throws Exception {
        String admission = admission("REPEAT", "REPEAT");
        String rejected = admission("REPEAT-REJECTED", "").replace("^^^HOSP_A^MR", "");

        assertThat(get(send(admission), "/MSA-1")).isEqualTo("AA");
        assertThat(get(send(admission), "/MSA-1")).isEqualTo("AA");
        assertThat(get(send(rejected), "/MSA-1")).isEqualTo("AE");
        assertThat(get(send(rejected), "/MSA-1")).isEqualTo("AE");

        assertThat(statuses("REPEAT")).containsExactly("SUCCEEDED", "DUPLICATE");
        assertThat(statuses("REPEAT-REJECTED")).containsExactly("REJECTED", "DUPLICATE");
        assertThat(patients("REPEAT")).isEqualTo(1);
    }

    @Test
    void saysWhatIsWrongWithARejectedMessage() throws Exception {
        Message answer = send(admission("REJECTED", "").replace("^^^HOSP_A^MR", ""));

        assertThat(get(answer, "/MSA-1")).isEqualTo("AE");
        assertThat(get(answer, "/ERR-2-1")).isEqualTo("PID");
        assertThat(get(answer, "/ERR-2-3")).isEqualTo("3");
        assertThat(get(answer, "/ERR-3-1")).isEqualTo("101");
        assertThat(get(answer, "/ERR-4")).isEqualTo("E");
        assertThat(get(answer, "/ERR-8")).contains("no medical record number");
    }

    @Test
    void answersAReusedControlIdWithAnError() throws Exception {
        assertThat(get(send(admission("REUSED", "REUSED-1")), "/MSA-1")).isEqualTo("AA");

        Message answer = send(admission("REUSED", "REUSED-2"));

        assertThat(get(answer, "/MSA-1")).isEqualTo("AE");
        assertThat(get(answer, "/ERR-3-1")).isEqualTo("205");
        assertThat(patients("REUSED-2")).isZero();
    }

    @Test
    void refusesWhatTheHeaderRulesOut() throws Exception {
        Message type = send(admission("TYPE", "REFUSED").replace("ADT^A01^ADT_A01", "ADT^A02^ADT_A02"));
        assertThat(get(type, "/MSA-1")).isEqualTo("AR");
        assertThat(get(type, "/ERR-3-1")).isEqualTo("201");
        assertThat(get(type, "/ERR-8")).isEqualTo(
                "Only ADT^A01, ADT^A03, ADT^A08, ADT^A11, ADT^A13, ADT^A40 and ORU^R01 messages are supported");

        Message training = send(admission("TRAINING", "REFUSED").replace("|P|2.5.1", "|T|2.5.1"));
        assertThat(get(training, "/MSA-1")).isEqualTo("AR");
        assertThat(get(training, "/MSH-11")).isEqualTo("T");
        assertThat(get(training, "/ERR-3-1")).isEqualTo("202");

        Message noProcessingId = send(admission("NO-PROCESSING-ID", "REFUSED").replace("|P|2.5.1", "||2.5.1"));
        assertThat(get(noProcessingId, "/MSA-1")).isEqualTo("AR");
        assertThat(get(noProcessingId, "/ERR-3-1")).isEqualTo("101");

        Message version = send(admission("VERSION", "REFUSED").replace("|2.5.1", "|2.4"));
        assertThat(get(version, "/MSA-1")).isEqualTo("AR");
        assertThat(get(version, "/ERR-3-1")).isEqualTo("203");

        Message mode = send(admission("MODE", "REFUSED").replace("|2.5.1", "|2.5.1|||AL|AL"));
        assertThat(get(mode, "/MSA-1")).isEqualTo("AR");

        // Stored, so that somebody can see what was sent, but never used.
        assertThat(statuses("TYPE")).containsExactly("REJECTED");
        assertThat(statuses("TRAINING")).containsExactly("REJECTED");
        assertThat(statuses("NO-PROCESSING-ID")).containsExactly("REJECTED");
        assertThat(statuses("VERSION")).containsExactly("REJECTED");
        assertThat(statuses("MODE")).containsExactly("REJECTED");
        assertThat(patients("REFUSED")).isZero();
    }

    @Test
    void asksTheSenderToTryAgainWhileTheDatabaseIsDown() throws Exception {
        String admission = admission("DB-DOWN", "DB-DOWN");
        databaseConnection.disable();
        try {
            Message answer = send(admission);

            assertThat(get(answer, "/MSA-1")).isEqualTo("AR");
            assertThat(get(answer, "/MSA-2")).isEqualTo("DB-DOWN");
            assertThat(get(answer, "/ERR-3-1")).isEqualTo("207");
            assertThat(get(answer, "/ERR-8")).contains("Send it again later");
        } finally {
            databaseConnection.enable();
        }
        assertThat(patients("DB-DOWN")).isZero();

        // On the same connection, which has survived. The sender sends again until it is accepted, as a sender does
        // after AR: right after the outage, the pool may still hand out a database connection that broke during it.
        Message answer = send(admission);
        for (int resent = 0; resent < POOLED_CONNECTIONS && get(answer, "/MSA-1").equals("AR"); resent++) {
            assertThat(get(answer, "/ERR-3-1")).isEqualTo("207");
            answer = send(admission);
        }
        assertThat(get(answer, "/MSA-1")).isEqualTo("AA");
        assertThat(statuses("DB-DOWN")).containsExactly("SUCCEEDED");
        assertThat(patients("DB-DOWN")).isEqualTo(1);
    }

    private Message send(String message) throws Exception {
        return sender.getInitiator().sendAndReceive(hapi.getPipeParser().parse(message));
    }

    private static String get(Message message, String field) throws HL7Exception {
        return new Terser(message).get(field);
    }

    private static String admission(String controlId, String patient) throws IOException {
        return example("adt-a01-admission.hl7", patient).replace("MSG00001", controlId);
    }

    private static String labResults(String controlId, String patient) throws IOException {
        return example("oru-r01-electrolytes.hl7", patient).replace("LAB00001", controlId)
                .replace("L26-1001", controlId);
    }

    private static String example(String name, String patient) throws IOException {
        return Files.readString(ComposeFile.REPO_ROOT.resolve("fixtures/hl7").resolve(name), StandardCharsets.US_ASCII)
                .replace("12345^^^", patient + "^^^").replace("V9001^^^", "V-" + patient + "^^^");
    }

    private List<String> statuses(String controlId) {
        return jdbc.sql("select status from inbound_message where control_id = :id order by received_at")
                .param("id", controlId).query(String.class).list();
    }

    private List<String> storedPayloads(String controlId) {
        return jdbc.sql("select payload from inbound_message where control_id = :id")
                .param("id", controlId).query(byte[].class).list().stream()
                .map(payload -> new String(payload, StandardCharsets.US_ASCII)).toList();
    }

    private static int patients(String recordNumber) {
        return search(recordNumber).getEntry().size();
    }

    private static String familyName(String recordNumber) {
        return ((Patient) search(recordNumber).getEntryFirstRep().getResource()).getNameFirstRep().getFamily();
    }

    private static Bundle search(String recordNumber) {
        return FhirContext.forR4Cached().newRestfulGenericClient(FHIR.baseUrl()).search().forResource(Patient.class)
                .where(Patient.IDENTIFIER.exactly().systemAndCode("https://hospital-a.example/mrn", recordNumber))
                .cacheControl(new CacheControlDirective().setNoCache(true)).returnBundle(Bundle.class).execute();
    }
}
