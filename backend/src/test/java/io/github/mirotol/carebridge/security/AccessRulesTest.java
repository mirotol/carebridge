package io.github.mirotol.carebridge.security;

import static org.assertj.core.api.Assertions.assertThat;
import static io.github.mirotol.carebridge.security.UiCsrfToken.uiCsrfToken;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Arrays;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import io.github.mirotol.carebridge.fhir.LabReportDirectory;
import io.github.mirotol.carebridge.fhir.PatientDirectory;
import io.github.mirotol.carebridge.ingestion.IngestionStandIns;
import io.github.mirotol.carebridge.messaging.MessageStore;

/**
 * Every endpoint, for somebody who is not logged in, an operator and a supervisor. The stand-ins answer with
 * nothing, so an allowed request may well end in 404 or 500. What matters here is whether it got past the rules.
 */
@WebMvcTest
@Import({SecurityConfiguration.class, IngestionStandIns.class})
class AccessRulesTest {

    private static final String ID = "3f0c1a52-7c1e-4b7a-9f0e-2d6b8a1c4e5f";

    /** Who may call an endpoint, from the widest group to the narrowest. */
    enum Allowed {
        EVERYBODY, LOGGED_IN, OPERATOR, SUPERVISOR, NOBODY;

        boolean includes(Role role) {
            return switch (this) {
                case EVERYBODY, LOGGED_IN, OPERATOR -> true;
                case SUPERVISOR -> role == Role.SUPERVISOR;
                case NOBODY -> false;
            };
        }
    }

    record Endpoint(HttpMethod method, String path, Allowed allowed) {

        @Override
        public String toString() {
            return method + " " + path;
        }
    }

    private static final Endpoint[] ENDPOINTS = {
            // Until senders have tokens (M7, PR 2).
            new Endpoint(HttpMethod.POST, "/api/messages/hl7", Allowed.EVERYBODY),
            new Endpoint(HttpMethod.GET, "/api/session", Allowed.LOGGED_IN),
            new Endpoint(HttpMethod.GET, "/api/messages", Allowed.OPERATOR),
            new Endpoint(HttpMethod.GET, "/api/messages?status=FAILED", Allowed.OPERATOR),
            new Endpoint(HttpMethod.GET, "/api/messages/" + ID, Allowed.OPERATOR),
            new Endpoint(HttpMethod.GET, "/api/messages/" + ID + "/attempts", Allowed.OPERATOR),
            new Endpoint(HttpMethod.POST, "/api/messages/" + ID + "/retry", Allowed.OPERATOR),
            new Endpoint(HttpMethod.GET, "/api/messages/" + ID + "/payload", Allowed.SUPERVISOR),
            new Endpoint(HttpMethod.GET, "/api/messages/" + ID + "/patients", Allowed.SUPERVISOR),
            new Endpoint(HttpMethod.GET, "/api/patients?family=koss", Allowed.SUPERVISOR),
            new Endpoint(HttpMethod.GET, "/api/patients?identifier=a|b", Allowed.SUPERVISOR),
            new Endpoint(HttpMethod.GET, "/api/patients/1000", Allowed.SUPERVISOR),
            new Endpoint(HttpMethod.GET, "/api/patients/1000/lab-reports", Allowed.SUPERVISOR),
            // The operator UI: its page and the files it loads, which hold no data.
            new Endpoint(HttpMethod.GET, "/", Allowed.EVERYBODY),
            new Endpoint(HttpMethod.GET, "/index.html", Allowed.EVERYBODY),
            new Endpoint(HttpMethod.GET, "/favicon.svg", Allowed.EVERYBODY),
            new Endpoint(HttpMethod.GET, "/assets/index-abc123.js", Allowed.EVERYBODY),
            new Endpoint(HttpMethod.GET, "/login", Allowed.EVERYBODY),
            new Endpoint(HttpMethod.GET, "/messages", Allowed.EVERYBODY),
            new Endpoint(HttpMethod.GET, "/messages/" + ID, Allowed.EVERYBODY),
            new Endpoint(HttpMethod.GET, "/patients", Allowed.EVERYBODY),
            new Endpoint(HttpMethod.GET, "/patients/1000", Allowed.EVERYBODY),
            // Not listed, so refused, also when they do not exist.
            new Endpoint(HttpMethod.DELETE, "/api/messages/" + ID, Allowed.NOBODY),
            new Endpoint(HttpMethod.PUT, "/api/patients/1000", Allowed.NOBODY),
            new Endpoint(HttpMethod.POST, "/api/patients", Allowed.NOBODY),
            new Endpoint(HttpMethod.GET, "/api/messages/" + ID + "/payload/more", Allowed.NOBODY),
            new Endpoint(HttpMethod.GET, "/api/nothing", Allowed.NOBODY),
            new Endpoint(HttpMethod.GET, "/actuator/health", Allowed.NOBODY),
            new Endpoint(HttpMethod.GET, "/messages/" + ID + "/more", Allowed.NOBODY),
            new Endpoint(HttpMethod.GET, "/nothing", Allowed.NOBODY),
    };

    @Autowired
    private MockMvc http;

    @MockitoBean
    private MessageStore messages;

    @MockitoBean
    private PatientDirectory patients;

    @MockitoBean
    private LabReportDirectory labReports;

    static Stream<Endpoint> endpoints() {
        return Arrays.stream(ENDPOINTS);
    }

    static Stream<Arguments> endpointsAndRoles() {
        return endpoints().flatMap(endpoint -> Arrays.stream(Role.values()).map(role -> Arguments.of(endpoint, role)));
    }

    @ParameterizedTest
    @MethodSource("endpoints")
    void letsNobodyInWithoutALoginExceptWhereEverybodyMay(Endpoint endpoint) throws Exception {
        var answer = http.perform(send(endpoint)).andReturn().getResponse();

        if (endpoint.allowed() == Allowed.EVERYBODY) {
            assertThat(answer.getStatus()).isNotIn(401, 403);
        } else {
            assertThat(answer.getStatus()).isEqualTo(401);
            assertThat(answer.getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
            assertThat(answer.getContentAsString()).contains("You are not logged in, or your session has ended");
            // A redirect to a login page would be no use to the operator UI or to a program.
            assertThat(answer.getHeader("Location")).isNull();
        }
    }

    @ParameterizedTest
    @MethodSource("endpointsAndRoles")
    void letsEachRoleDoWhatItMayAndNothingElse(Endpoint endpoint, Role role) throws Exception {
        var answer = http.perform(send(endpoint).with(user("someone").roles(role.name()))).andReturn().getResponse();

        if (endpoint.allowed().includes(role)) {
            assertThat(answer.getStatus()).isNotIn(401, 403);
        } else {
            assertThat(answer.getStatus()).isEqualTo(403);
            assertThat(answer.getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
            assertThat(answer.getContentAsString()).contains("Your role does not allow this");
        }
    }

    @Test
    void refusesARetryWithoutACsrfToken() throws Exception {
        http.perform(request(HttpMethod.POST, "/api/messages/{id}/retry", ID).with(user("ada").roles("SUPERVISOR")))
                .andExpect(status().isForbidden())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("The request has no valid CSRF token. Load the page again"));
    }

    @Test
    void refusesARetryWithAWrongCsrfToken() throws Exception {
        http.perform(request(HttpMethod.POST, "/api/messages/{id}/retry", ID)
                        .with(user("ada").roles("SUPERVISOR"))
                        .with(UiCsrfToken.with("the-real-token", "a-guessed-token")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.detail").value("The request has no valid CSRF token. Load the page again"));
    }

    @Test
    void takesTheCsrfTokenFromTheHeaderThatTheUiSends() throws Exception {
        var cookie = http.perform(request(HttpMethod.GET, "/api/session").with(user("ada").roles("OPERATOR")))
                .andReturn().getResponse().getCookie("XSRF-TOKEN");
        assertThat(cookie).isNotNull();

        // As the UI does it: the value of the cookie, unchanged, in the header, and the cookie itself.
        http.perform(request(HttpMethod.POST, "/api/messages/{id}/retry", ID)
                        .with(user("ada").roles("OPERATOR"))
                        .cookie(cookie)
                        .header("X-XSRF-TOKEN", cookie.getValue()))
                .andExpect(status().isNotFound());
        // A header without the cookie is worth nothing, so another site cannot guess its way in.
        http.perform(request(HttpMethod.POST, "/api/messages/{id}/retry", ID)
                        .with(user("ada").roles("OPERATOR"))
                        .header("X-XSRF-TOKEN", cookie.getValue()))
                .andExpect(status().isForbidden());
    }

    @Test
    void acceptsHl7WithoutACsrfToken() throws Exception {
        var answer = http.perform(request(HttpMethod.POST, "/api/messages/hl7")
                .contentType("application/hl7-v2").content("MSH")).andReturn().getResponse();

        assertThat(answer.getStatus()).isNotIn(401, 403);
    }

    @Test
    void givesTheUiACsrfTokenInACookieThatItCanRead() throws Exception {
        var cookie = http.perform(request(HttpMethod.GET, "/api/session")).andReturn().getResponse()
                .getCookie("XSRF-TOKEN");

        assertThat(cookie).isNotNull();
        assertThat(cookie.getValue()).isNotBlank();
        assertThat(cookie.isHttpOnly()).isFalse();
    }

    @Test
    void sendsSecurityHeaders() throws Exception {
        http.perform(request(HttpMethod.GET, "/api/messages").with(user("ada").roles("OPERATOR")))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("X-Frame-Options", "DENY"));
    }

    private static MockHttpServletRequestBuilder send(Endpoint endpoint) {
        var request = request(endpoint.method(), endpoint.path());
        if (endpoint.method() == HttpMethod.POST && endpoint.path().equals("/api/messages/hl7")) {
            return request.contentType("application/hl7-v2").content("MSH");
        }
        // With a valid token, so that only the rules for the role are tested here.
        return endpoint.method() == HttpMethod.GET ? request : request.with(uiCsrfToken());
    }
}
