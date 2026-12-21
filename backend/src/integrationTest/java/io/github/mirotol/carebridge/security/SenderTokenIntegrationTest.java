package io.github.mirotol.carebridge.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.testcontainers.postgresql.PostgreSQLContainer;

import io.github.mirotol.carebridge.ComposeFile;

/**
 * Sender tokens over HTTP, with the real database and the real command. There is no FHIR server: a message that gets
 * in is stored and waits for one, which is all that matters here.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "carebridge.retry.poll-interval=1h",
        "carebridge.fhir.base-url=http://127.0.0.1:9/fhir"})
@AutoConfigureRestTestClient
@ExtendWith(OutputCaptureExtension.class)
class SenderTokenIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Database {

        @Bean
        @ServiceConnection
        PostgreSQLContainer appDatabase() {
            return new PostgreSQLContainer(ComposeFile.image("app-db"));
        }
    }

    @Autowired
    private RestTestClient http;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private PostgreSQLContainer database;

    @BeforeEach
    void forgetWhatOtherTestsLeft() {
        jdbc.sql("delete from sender_token").update();
        jdbc.sql("delete from processing_attempt").update();
        jdbc.sql("delete from inbound_message").update();
    }

    @Test
    void createsATokenWithTheCommandThatTheSenderCanThenUse(CapturedOutput output) throws IOException {
        var created = command("create", "hospital-a-engine", "hospital-a");

        assertThat(created.status()).as(created.err()).isZero();
        String token = created.out().strip();
        assertThat(token).startsWith("cbs_");
        // Only its SHA-256 hash.
        assertThat(jdbc.sql("select token_hash from sender_token").query(byte[].class).single())
                .isEqualTo(SenderTokenValues.hash(token).orElseThrow());

        post(token, admission()).expectStatus().isAccepted();
        assertThat(storedMessages()).isEqualTo(1);
        assertThat(jdbc.sql("select sent_by from inbound_message").query(String.class).single())
                .isEqualTo("hospital-a-engine");
        assertThat(jdbc.sql("select concat_ws(' ', event, actor_type, subject, detail) from audit_entry "
                        + "where event = 'SENDER_TOKEN_CREATED' and subject = 'hospital-a-engine'")
                .query(String.class).list())
                .containsExactly("SENDER_TOKEN_CREATED COMMAND_LINE hospital-a-engine for hospital-a");
        assertThat(jdbc.sql("select count(*) from audit_entry where concat_ws(' ', actor_name, subject, detail) "
                + "like '%' || ? || '%'").param(token).query(Long.class).single()).isZero();
        assertThat(command("list").out()).contains("hospital-a-engine", "hospital-a").doesNotContain(token);
        assertThat(output).doesNotContain(token);
    }

    @Test
    void stopsARevokedTokenAtOnce(CapturedOutput output) throws IOException {
        String token = command("create", "hospital-a-engine", "hospital-a").out().strip();
        post(token, admission()).expectStatus().isAccepted();

        assertThat(command("revoke", "hospital-a-engine").status()).isZero();

        post(token, admission().replace("MSG00001", "MSG00002"))
                .expectStatus().isUnauthorized()
                .expectHeader().valueEquals(HttpHeaders.WWW_AUTHENTICATE,
                        "Bearer realm=\"CareBridge\", error=\"invalid_token\"")
                .expectBody().jsonPath("$.detail").isEqualTo("The sender token is unknown or has been revoked");
        assertThat(storedMessages()).isEqualTo(1);
        assertThat(output).contains("Refused a request with a sender token that is unknown or revoked")
                .doesNotContain(token);
    }

    @Test
    void rotatesATokenWithASecondOneForTheSameSource() throws IOException {
        String old = command("create", "engine-2025", "hospital-a").out().strip();
        String next = command("create", "engine-2026", "hospital-a").out().strip();

        post(old, admission()).expectStatus().isAccepted();
        post(next, admission().replace("MSG00001", "MSG00002")).expectStatus().isAccepted();
        command("revoke", "engine-2025");

        post(old, admission().replace("MSG00001", "MSG00003")).expectStatus().isUnauthorized();
        post(next, admission().replace("MSG00001", "MSG00004")).expectStatus().isAccepted();
    }

    @Test
    void refusesAndDoesNotStoreAMessageFromAnotherSource(CapturedOutput output) throws IOException {
        String laboratory = command("create", "lab-engine", "hospital-a-lab").out().strip();

        var answer = post(laboratory, admission())
                .expectStatus().isForbidden()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectHeader().valueEquals(HttpHeaders.WWW_AUTHENTICATE,
                        "Bearer realm=\"CareBridge\", error=\"insufficient_scope\"")
                .expectBody(String.class).returnResult().getResponseBody();

        assertThat(answer).contains("may send only for hospital-a-lab").doesNotContain("12345", "Example", "ADT1");
        assertThat(storedMessages()).isZero();
        assertThat(output).contains("Refused a message from sender lab-engine").doesNotContain("Example^Ada", laboratory);
    }

    @Test
    void refusesALoggedInUserWithoutAToken() throws IOException {
        RestTestClient supervisor = TestLogins.as(Role.SUPERVISOR, http, jdbc);

        supervisor.post().uri("/api/messages/hl7")
                .contentType(MediaType.valueOf("application/hl7-v2"))
                .body(admission().getBytes(StandardCharsets.US_ASCII))
                .exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().valueEquals(HttpHeaders.WWW_AUTHENTICATE, "Bearer realm=\"CareBridge\"");
        assertThat(storedMessages()).isZero();
    }

    @Test
    void refusesASourceThatIsNotConfigured() {
        var result = command("create", "engine", "hospital-b");

        assertThat(result.status()).isEqualTo(SenderCommands.FAILED);
        assertThat(result.err()).contains("Not a configured source: hospital-b. The sources are hospital-a, "
                + "hospital-a-lab");
    }

    @Test
    void recordsEachRefusedRequestWithoutItsToken() throws IOException {
        long last = jdbc.sql("select coalesce(max(id), 0) from audit_entry").query(Long.class).single();
        String laboratory = command("create", "lab-engine", "hospital-a-lab").out().strip();
        command("revoke", "lab-engine");
        command("revoke", "lab-engine");
        String admissions = command("create", "admission-engine", "hospital-a-lab").out().strip();

        http.post().uri("/api/messages/hl7").contentType(MediaType.valueOf("application/hl7-v2"))
                .body(admission().getBytes(StandardCharsets.US_ASCII)).exchange().expectStatus().isUnauthorized();
        post(laboratory, admission()).expectStatus().isUnauthorized();
        post(admissions, admission()).expectStatus().isForbidden();

        assertThat(jdbc.sql("select concat_ws(' ', event, actor_type, actor_name, subject, detail) from audit_entry "
                        + "where id > ? order by id").param(last).query(String.class).list())
                .as("revoking a revoked token changes nothing, so it is recorded once")
                .containsExactly(
                        "SENDER_TOKEN_CREATED COMMAND_LINE " + System.getProperty("user.name")
                                + " lab-engine for hospital-a-lab",
                        "SENDER_TOKEN_REVOKED COMMAND_LINE " + System.getProperty("user.name") + " lab-engine",
                        "SENDER_TOKEN_CREATED COMMAND_LINE " + System.getProperty("user.name")
                                + " admission-engine for hospital-a-lab",
                        "MESSAGE_REFUSED UNKNOWN no sender token",
                        "MESSAGE_REFUSED UNKNOWN a sender token that is unknown or revoked",
                        "MESSAGE_REFUSED SENDER admission-engine a source that the token may not send for");
    }

    @Test
    void keepsTokensInShape() {
        byte[] hash = new byte[32];
        assertThatExceptionOfType(DataIntegrityViolationException.class)
                .isThrownBy(() -> insert("Engine", hash, "{hospital-a}"));
        assertThatExceptionOfType(DataIntegrityViolationException.class)
                .isThrownBy(() -> insert("engine", new byte[31], "{hospital-a}"));
        assertThatExceptionOfType(DataIntegrityViolationException.class)
                .isThrownBy(() -> insert("engine", hash, "{}"));
        assertThatExceptionOfType(DataIntegrityViolationException.class)
                .isThrownBy(() -> insert("engine", hash, "{hospital-a,NULL}"));
        insert("engine", hash, "{hospital-a}");
        assertThatExceptionOfType(DataIntegrityViolationException.class)
                .isThrownBy(() -> insert("engine-2", hash, "{hospital-a}"));
    }

    private void insert(String name, byte[] hash, String sources) {
        jdbc.sql("insert into sender_token (name, token_hash, sources) values (?, ?, cast(? as text[]))")
                .params(name, hash, sources).update();
    }

    private RestTestClient.ResponseSpec post(String token, String message) {
        return http.post().uri("/api/messages/hl7")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.valueOf("application/hl7-v2"))
                .body(message.getBytes(StandardCharsets.US_ASCII))
                .exchange();
    }

    private int storedMessages() {
        return jdbc.sql("select count(*) from inbound_message").query(Integer.class).single();
    }

    private static String admission() throws IOException {
        return Files.readString(ComposeFile.REPO_ROOT.resolve("fixtures/hl7/adt-a01-admission.hl7"));
    }

    private record Result(int status, String out, String err) {
    }

    /** Runs the sender command as scripts/senders.sh would. */
    private Result command(String... arguments) {
        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        String[] args = new String[arguments.length + 4];
        args[0] = SenderCommand.NAME;
        System.arraycopy(arguments, 0, args, 1, arguments.length);
        args[arguments.length + 1] = "--spring.datasource.url=" + database.getJdbcUrl();
        args[arguments.length + 2] = "--spring.datasource.username=" + database.getUsername();
        args[arguments.length + 3] = "--spring.datasource.password=" + database.getPassword();
        int status = SenderCommand.run(args, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        return new Result(status, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }
}
