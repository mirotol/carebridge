package io.github.mirotol.carebridge.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.HttpCookie;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.springframework.util.LinkedMultiValueMap;

/**
 * Logs in over HTTP as the operator UI does, for tests that use the API. Each test run makes up its own passwords,
 * so there is none in the repository.
 */
public final class TestLogins {

    /** What a browser keeps between requests. */
    public record Session(String sessionId, String csrfToken) {
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    private TestLogins() {
    }

    /** A new random password that follows the rules. */
    public static String newPassword() {
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Creates the user, or gives them this password and role if they exist, and enables them. */
    public static void createUser(JdbcClient jdbc, String userName, Role role, String password) {
        jdbc.sql("""
                insert into user_account (user_name, password_hash, role) values (:name, :hash, :role)
                on conflict (user_name) do update set password_hash = :hash, role = :role, enabled = true
                """)
                .param("name", userName)
                .param("hash", PasswordEncoderFactories.createDelegatingPasswordEncoder().encode(password))
                .param("role", role.name())
                .update();
    }

    /** A client that sends the cookies and the CSRF header of a user with this role. */
    public static RestTestClient as(Role role, RestTestClient http, JdbcClient jdbc) {
        String userName = "test-" + role.name().toLowerCase();
        String password = newPassword();
        createUser(jdbc, userName, role, password);
        Session session = logIn(http, userName, password)
                .orElseThrow(() -> new AssertionError("The test user could not log in"));
        return http.mutate()
                .defaultCookie("JSESSIONID", session.sessionId())
                .defaultCookie("XSRF-TOKEN", session.csrfToken())
                .defaultHeader("X-XSRF-TOKEN", session.csrfToken())
                .build();
    }

    /** @return nothing if the login was refused */
    public static Optional<Session> logIn(RestTestClient http, String userName, String password) {
        // Like the UI: first a request that gives a CSRF token, which the login needs.
        String before = csrfToken(http.get().uri("/api/session").exchange()
                .expectStatus().isUnauthorized()
                .expectBody().returnResult());
        var form = new LinkedMultiValueMap<String, String>();
        form.add("username", userName);
        form.add("password", password);
        var login = http.post().uri(SecurityConfiguration.LOGIN)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .cookie("XSRF-TOKEN", before)
                .header("X-XSRF-TOKEN", before)
                .body(form)
                .exchange()
                .expectBody().returnResult();
        if (login.getStatus() == HttpStatus.UNAUTHORIZED) {
            return Optional.empty();
        }
        assertThat(login.getStatus()).isEqualTo(HttpStatus.NO_CONTENT);
        String sessionId = cookie(login, "JSESSIONID").orElseThrow(() -> new AssertionError("No session cookie"));
        // The token from before the login is no longer valid. The next request gets a new one.
        String after = csrfToken(http.get().uri("/api/session").cookie("JSESSIONID", sessionId).exchange()
                .expectStatus().isOk()
                .expectBody().returnResult());
        assertThat(after).isNotEqualTo(before);
        return Optional.of(new Session(sessionId, after));
    }

    private static String csrfToken(EntityExchangeResult<?> result) {
        return cookie(result, "XSRF-TOKEN").orElseThrow(() -> new AssertionError("No CSRF token"));
    }

    /** The last value that the answer sets, which is the one that a browser keeps. Empty if it is deleted. */
    public static Optional<String> cookie(EntityExchangeResult<?> result, String name) {
        List<String> headers = result.getResponseHeaders().getOrEmpty(HttpHeaders.SET_COOKIE);
        return headers.stream()
                .flatMap(header -> HttpCookie.parse(header).stream())
                .filter(cookie -> cookie.getName().equals(name))
                .reduce((first, second) -> second)
                .map(HttpCookie::getValue);
    }
}
