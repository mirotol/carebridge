package io.github.mirotol.carebridge.security;

import java.util.Set;
import java.util.UUID;

import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient;

/** Gives tests a sender token, made as the command makes it. Each test run makes up its own. */
public final class TestSenders {

    /** Both configured sources, so that one client can send admissions and lab results. */
    private static final Set<String> ALL_SOURCES = Set.of("hospital-a", "hospital-a-lab");

    private TestSenders() {
    }

    /** @return a new token for these sources, under a new name */
    public static String newToken(JdbcClient jdbc, String... sources) {
        String token = SenderTokenValues.newToken();
        String name = "test-sender-" + UUID.randomUUID();
        if (!new SenderTokens(jdbc).create(name, SenderTokenValues.hash(token).orElseThrow(), Set.of(sources))) {
            throw new IllegalStateException("The name of a test sender was taken");
        }
        return token;
    }

    /** A client that sends a new token for every configured source, and no cookies. */
    public static RestTestClient sender(RestTestClient http, JdbcClient jdbc) {
        String token = newToken(jdbc, ALL_SOURCES.toArray(String[]::new));
        return http.mutate().defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token).build();
    }
}
