package io.github.mirotol.carebridge.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.transaction.support.TransactionOperations;
import org.testcontainers.postgresql.PostgreSQLContainer;

import io.github.mirotol.carebridge.ComposeFile;
import io.github.mirotol.carebridge.audit.AuditPage;
import io.github.mirotol.carebridge.audit.AuditQuery;
import io.github.mirotol.carebridge.audit.AuditRecord;
import io.github.mirotol.carebridge.audit.AuditTrail;
import io.github.mirotol.carebridge.audit.AuditUnavailableException;

/**
 * Logs in and out over HTTP, with the real database and the real user command. There is no FHIR server: nothing
 * here needs one, and the address below is one where nothing listens.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
        "carebridge.retry.poll-interval=1h",
        "carebridge.fhir.base-url=http://127.0.0.1:9/fhir"})
@AutoConfigureRestTestClient
class LoginIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Database {

        @Bean
        @ServiceConnection
        PostgreSQLContainer appDatabase() {
            return new PostgreSQLContainer(ComposeFile.image("app-db"));
        }
    }

    private static final String WRONG = "The user name or password is wrong";

    @Autowired
    private RestTestClient http;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private PostgreSQLContainer database;

    @Autowired
    private ApplicationContext context;

    @BeforeEach
    void forgetTheUsersOfOtherTests() {
        jdbc.sql("delete from user_account").update();
    }

    @Test
    void hasNoUserUntilSomebodyCreatesOneAndNoDefaultUser() {
        assertThat(jdbc.sql("select count(*) from user_account").query(Integer.class).single()).isZero();
        // Spring Boot would otherwise make a user "user" with a password that it writes to the log.
        assertThat(context.getBeanNamesForType(InMemoryUserDetailsManager.class)).isEmpty();
        assertThat(context.getBean(UserDetailsService.class)).isInstanceOf(AccountUserDetailsService.class);
        assertThat(TestLogins.logIn(http, "user", "user")).isEmpty();
    }

    @Test
    void createsAUserWithTheCommandWhoCanThenLogIn() {
        String password = TestLogins.newPassword();

        var result = command(password + "\n", "create", "Ada", "SUPERVISOR");

        assertThat(result.status()).as(result.output()).isZero();
        assertThat(result.output()).contains("Created ada with the role SUPERVISOR").doesNotContain(password);
        assertThat(jdbc.sql("select password_hash from user_account where user_name = 'ada'").query(String.class)
                .single()).startsWith("{bcrypt}").doesNotContain(password);
        var session = TestLogins.logIn(http, "ada", password).orElseThrow();
        http.get().uri("/api/session").cookie("JSESSIONID", session.sessionId()).exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.userName").isEqualTo("ada")
                .jsonPath("$.role").isEqualTo("SUPERVISOR");
    }

    @Test
    void changesAPasswordWithTheCommand() {
        String old = TestLogins.newPassword();
        String changed = TestLogins.newPassword();
        TestLogins.createUser(jdbc, "ada", Role.OPERATOR, old);

        assertThat(command(changed + "\n", "password", "ada").status()).isZero();

        assertThat(TestLogins.logIn(http, "ada", old)).isEmpty();
        assertThat(TestLogins.logIn(http, "ada", changed)).isPresent();
    }

    @Test
    void stopsADisabledUserFromLoggingInUntilTheyAreEnabledAgain() {
        String password = TestLogins.newPassword();
        TestLogins.createUser(jdbc, "ada", Role.OPERATOR, password);
        var open = TestLogins.logIn(http, "ada", password).orElseThrow();

        assertThat(command("", "disable", "ada").status()).isZero();
        assertThat(TestLogins.logIn(http, "ada", password)).isEmpty();
        // A limit: the session that was open stays open until it ends by itself or the user logs out.
        http.get().uri("/api/session").cookie("JSESSIONID", open.sessionId()).exchange().expectStatus().isOk();

        assertThat(command("", "enable", "ada").status()).isZero();
        assertThat(TestLogins.logIn(http, "ada", password)).isPresent();
    }

    @Test
    void neverTellsWhetherAUserNameExists() {
        String password = TestLogins.newPassword();
        TestLogins.createUser(jdbc, "ada", Role.OPERATOR, password);
        TestLogins.createUser(jdbc, "bob", Role.OPERATOR, password);
        jdbc.sql("update user_account set enabled = false where user_name = 'bob'").update();

        for (String userName : new String[] {"ada", "bob", "nobody"}) {
            String token = TestLogins.cookie(http.get().uri("/api/session").exchange().expectBody().returnResult(),
                    "XSRF-TOKEN").orElseThrow();
            http.post().uri("/api/login")
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .cookie("XSRF-TOKEN", token)
                    .header("X-XSRF-TOKEN", token)
                    .body("username=" + userName + "&password=" + (userName.equals("ada") ? "wrong" : password))
                    .exchange()
                    .expectStatus().isUnauthorized()
                    .expectBody().jsonPath("$.detail").isEqualTo(WRONG);
        }
    }

    @Test
    void endsTheSessionAtLogout() {
        String password = TestLogins.newPassword();
        TestLogins.createUser(jdbc, "ada", Role.OPERATOR, password);
        var session = TestLogins.logIn(http, "ada", password).orElseThrow();

        var logout = http.post().uri("/api/logout")
                .cookie("JSESSIONID", session.sessionId())
                .cookie("XSRF-TOKEN", session.csrfToken())
                .header("X-XSRF-TOKEN", session.csrfToken())
                .exchange()
                .expectStatus().isNoContent()
                .expectBody().returnResult();

        assertThat(TestLogins.cookie(logout, "JSESSIONID")).hasValue("");
        // Even a copy of the old cookie no longer works.
        http.get().uri("/api/messages").cookie("JSESSIONID", session.sessionId()).exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void asksForTheCsrfTokenBeforeARetry() {
        RestTestClient operator = TestLogins.as(Role.OPERATOR, http, jdbc);
        UUID nobody = UUID.randomUUID();

        // Without the header, as another site would send it. The browser would still add the cookies.
        operator.mutate().defaultHeaders(headers -> headers.remove("X-XSRF-TOKEN")).build()
                .post().uri("/api/messages/{id}/retry", nobody).exchange()
                .expectStatus().isForbidden()
                .expectBody().jsonPath("$.detail").isEqualTo("The request has no valid CSRF token. Load the page again");
        operator.post().uri("/api/messages/{id}/retry", nobody).exchange().expectStatus().isNotFound();
    }

    @Test
    void keepsPatientDataFromAnOperator() {
        RestTestClient operator = TestLogins.as(Role.OPERATOR, http, jdbc);

        operator.get().uri("/api/messages").exchange().expectStatus().isOk();
        operator.get().uri("/api/messages/{id}/payload", UUID.randomUUID()).exchange().expectStatus().isForbidden();
        operator.get().uri("/api/patients?family=koss").exchange().expectStatus().isForbidden();
    }

    @Test
    void createsNoSessionForSomebodyWhoIsNotLoggedIn() {
        var answer = http.get().uri("/api/messages").exchange().expectStatus().isUnauthorized().expectBody().returnResult();

        assertThat(TestLogins.cookie(answer, "JSESSIONID")).isEmpty();
    }

    @Test
    void keepsTheSessionCookieAwayFromScriptsAndOtherSites() {
        String password = TestLogins.newPassword();
        TestLogins.createUser(jdbc, "ada", Role.OPERATOR, password);
        String token = TestLogins.cookie(http.get().uri("/api/session").exchange().expectBody().returnResult(),
                "XSRF-TOKEN").orElseThrow();

        var login = http.post().uri("/api/login")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .cookie("XSRF-TOKEN", token)
                .header("X-XSRF-TOKEN", token)
                .body("username=ada&password=" + password)
                .exchange().expectStatus().isNoContent().expectBody().returnResult();

        assertThat(login.getResponseHeaders().getOrEmpty(HttpHeaders.SET_COOKIE))
                .filteredOn(header -> header.startsWith("JSESSIONID="))
                .singleElement().asString()
                .contains("HttpOnly")
                .contains("SameSite=Strict");
    }

    @Test
    void recordsLoginsFailedLoginsAndLogoutsButNeverAPassword() {
        long last = lastEntry();
        String password = TestLogins.newPassword();
        TestLogins.createUser(jdbc, "ada", Role.OPERATOR, password);

        var session = TestLogins.logIn(http, "Ada", password).orElseThrow();
        assertThat(TestLogins.logIn(http, "ada", "wrong-" + password)).isEmpty();
        assertThat(TestLogins.logIn(http, "nobody", password)).isEmpty();
        // Somebody who typed their password into the wrong field: it must not end up in the trail.
        assertThat(TestLogins.logIn(http, password, password)).isEmpty();
        http.post().uri("/api/logout")
                .cookie("JSESSIONID", session.sessionId())
                .cookie("XSRF-TOKEN", session.csrfToken())
                .header("X-XSRF-TOKEN", session.csrfToken())
                .exchange()
                .expectStatus().isNoContent();

        assertThat(entriesAfter(last)).containsExactly(
                "LOGIN USER ada",
                "LOGIN_FAILED USER ada",
                "LOGIN_FAILED UNKNOWN null",
                "LOGIN_FAILED UNKNOWN null",
                "LOGOUT USER ada");
        assertThat(jdbc.sql("select count(*) from audit_entry where concat_ws(' ', actor_name, subject, detail) "
                + "like '%' || ? || '%'").param(password).query(Long.class).single()).isZero();
    }

    @Test
    void showsTheAuditTrailOnlyToASupervisorAndRecordsThatItWasRead() {
        RestTestClient operator = TestLogins.as(Role.OPERATOR, http, jdbc);
        RestTestClient supervisor = TestLogins.as(Role.SUPERVISOR, http, jdbc);
        long last = lastEntry();

        operator.get().uri("/api/audit").exchange().expectStatus().isForbidden();
        supervisor.get().uri("/api/audit?event=LOGIN&actor=test-operator&size=1").exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals(HttpHeaders.CACHE_CONTROL, "no-store")
                .expectBody()
                .jsonPath("$.entries.length()").isEqualTo(1)
                .jsonPath("$.entries[0].event").isEqualTo("LOGIN")
                .jsonPath("$.entries[0].actorName").isEqualTo("test-operator");
        // Nobody can change or remove an entry through CareBridge.
        supervisor.delete().uri("/api/audit").exchange().expectStatus().isForbidden();

        assertThat(entriesAfter(last)).containsExactly("AUDIT_TRAIL_READ USER test-supervisor");
    }

    @Test
    void recordsWhatTheUserCommandChangedAndWhoRanIt() {
        long last = lastEntry();
        String password = TestLogins.newPassword();

        command(password + "\n", "create", "ada", "OPERATOR");
        command("", "disable", "ada");
        command("", "disable", "nobody");
        command("", "enable", "ada");
        command(TestLogins.newPassword() + "\n", "password", "ada");

        String who = "COMMAND_LINE " + System.getProperty("user.name") + " ada";
        assertThat(jdbc.sql("select concat_ws(' ', event, actor_type, actor_name, subject, detail) from audit_entry "
                        + "where id > ? order by id").param(last).query(String.class).list())
                .as("there is no user named nobody, so nothing changed and there is nothing to record")
                .containsExactly(
                        "USER_CREATED " + who + " role OPERATOR",
                        "USER_DISABLED " + who,
                        "USER_ENABLED " + who,
                        "USER_PASSWORD_CHANGED " + who);
    }

    @Test
    void changesNothingIfTheCommandCannotRecordIt() {
        AuditTrail broken = new AuditTrail() {
            @Override
            public void record(AuditRecord entry) {
                throw new AuditUnavailableException(new DataAccessResourceFailureException("Broken for this test"));
            }

            @Override
            public AuditPage findPage(AuditQuery query) {
                throw new UnsupportedOperationException();
            }
        };
        var output = new ByteArrayOutputStream();
        var print = new PrintStream(output, true, StandardCharsets.UTF_8);
        var commands = new UserCommands(context.getBean(UserAccounts.class), broken,
                context.getBean(TransactionOperations.class), PasswordEncoderFactories.createDelegatingPasswordEncoder(),
                PasswordPrompt.lines(new ByteArrayInputStream((TestLogins.newPassword() + "\n")
                        .getBytes(StandardCharsets.UTF_8))), print, print);

        assertThat(commands.run(List.of("create", "ada", "OPERATOR"))).isNotZero();

        assertThat(output.toString(StandardCharsets.UTF_8)).contains("Nothing was changed");
        assertThat(jdbc.sql("select count(*) from user_account").query(Integer.class).single()).isZero();
    }

    @Test
    void keepsUserNamesAndHashesInShape() {
        assertThatExceptionOfType(DataIntegrityViolationException.class).isThrownBy(() -> insert("Ada", "{bcrypt}x", "OPERATOR"));
        assertThatExceptionOfType(DataIntegrityViolationException.class).isThrownBy(() -> insert("ada", "plain text", "OPERATOR"));
        assertThatExceptionOfType(DataIntegrityViolationException.class).isThrownBy(() -> insert("ada", "{bcrypt}x", "ADMIN"));
        insert("ada", "{bcrypt}x", "OPERATOR");
        assertThatExceptionOfType(DataIntegrityViolationException.class).isThrownBy(() -> insert("ada", "{bcrypt}y", "OPERATOR"));
        assertThat(jdbc.sql("select enabled from user_account").query(Boolean.class).single()).isTrue();
    }

    private void insert(String userName, String hash, String role) {
        jdbc.sql("insert into user_account (user_name, password_hash, role) values (?, ?, ?)")
                .params(userName, hash, role).update();
    }

    private long lastEntry() {
        return jdbc.sql("select coalesce(max(id), 0) from audit_entry").query(Long.class).single();
    }

    /** Event, kind of actor and name of each entry since then, oldest first. */
    private List<String> entriesAfter(long last) {
        return jdbc.sql("select event || ' ' || actor_type || ' ' || coalesce(actor_name, 'null') from audit_entry "
                + "where id > ? order by id").param(last).query(String.class).list();
    }

    private record Result(int status, String output) {
    }

    /** Runs the user command as scripts/users.sh would, with the password on standard input. */
    private Result command(String input, String... arguments) {
        var output = new ByteArrayOutputStream();
        var print = new PrintStream(output, true, StandardCharsets.UTF_8);
        String[] args = new String[arguments.length + 5];
        args[0] = UserCommand.NAME;
        System.arraycopy(arguments, 0, args, 1, arguments.length);
        args[arguments.length + 1] = "--password-stdin";
        args[arguments.length + 2] = "--spring.datasource.url=" + database.getJdbcUrl();
        args[arguments.length + 3] = "--spring.datasource.username=" + database.getUsername();
        args[arguments.length + 4] = "--spring.datasource.password=" + database.getPassword();
        int status = UserCommand.run(args, null, new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),
                print, print);
        return new Result(status, output.toString(StandardCharsets.UTF_8));
    }
}
