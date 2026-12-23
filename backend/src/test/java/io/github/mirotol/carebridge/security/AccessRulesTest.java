package io.github.mirotol.carebridge.security;

import static io.github.mirotol.carebridge.security.UiCsrfToken.uiCsrfToken;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.web.context.HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import io.github.mirotol.carebridge.audit.Actor;
import io.github.mirotol.carebridge.audit.AuditRecord;
import io.github.mirotol.carebridge.audit.Refusal;
import io.github.mirotol.carebridge.audit.TestAuditTrail;
import io.github.mirotol.carebridge.fhir.LabReportDirectory;
import io.github.mirotol.carebridge.fhir.PatientDirectory;
import io.github.mirotol.carebridge.fhir.PatientMatches;
import io.github.mirotol.carebridge.ingestion.IngestionStandIns;
import io.github.mirotol.carebridge.messaging.MessageStore;
import io.github.mirotol.carebridge.monitoring.SystemMonitor;

/**
 * Every endpoint, for somebody who is not logged in, an operator and a supervisor, and HL7 over HTTP for senders with
 * and without a token. The stand-ins answer with nothing, so an allowed request may well end in 404 or 500. What
 * matters here is whether it got past the rules.
 */
@WebMvcTest
@Import({SecurityConfiguration.class, IngestionStandIns.class, TestSenderTokens.class, TestAuditTrail.class})
class AccessRulesTest {

    private static final String ID = "3f0c1a52-7c1e-4b7a-9f0e-2d6b8a1c4e5f";

    private static final String HL7 = "/api/messages/hl7";

    /** A message from hospital-a, as configured in application.yaml. */
    private static final byte[] FROM_HOSPITAL_A =
            "MSH|^~\\&|ADT1|HOSP_A|CAREBRIDGE|CB|20261219083000||ADT^A01^ADT_A01|MSG1|P|2.5.1\r"
                    .getBytes(StandardCharsets.US_ASCII);

    private static final String NO_TOKEN = "Sending messages needs a sender token, in the header Authorization: "
            + "Bearer <token>";
    private static final String INVALID_TOKEN = "The sender token is unknown or has been revoked";

    /** A new name for each token, because the store lives as long as the application of the test. */
    private static final AtomicInteger SENDERS = new AtomicInteger();

    /** Who may call an endpoint, from the widest group to the narrowest. */
    enum Allowed {
        EVERYBODY, LOGGED_IN, OPERATOR, SUPERVISOR, NOBODY,
        /** Only with a sender token. A login is worth nothing there. */
        SENDER;

        boolean includes(Role role) {
            return switch (this) {
                case EVERYBODY, LOGGED_IN, OPERATOR -> true;
                case SUPERVISOR -> role == Role.SUPERVISOR;
                case NOBODY, SENDER -> false;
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
            new Endpoint(HttpMethod.POST, HL7, Allowed.SENDER),
            new Endpoint(HttpMethod.GET, "/api/session", Allowed.LOGGED_IN),
            new Endpoint(HttpMethod.GET, "/api/messages", Allowed.OPERATOR),
            new Endpoint(HttpMethod.GET, "/api/messages?status=FAILED", Allowed.OPERATOR),
            new Endpoint(HttpMethod.GET, "/api/messages/" + ID, Allowed.OPERATOR),
            new Endpoint(HttpMethod.GET, "/api/messages/" + ID + "/attempts", Allowed.OPERATOR),
            new Endpoint(HttpMethod.POST, "/api/messages/" + ID + "/retry", Allowed.OPERATOR),
            new Endpoint(HttpMethod.GET, "/api/overview", Allowed.OPERATOR),
            new Endpoint(HttpMethod.POST, "/api/overview", Allowed.NOBODY),
            new Endpoint(HttpMethod.POST, "/api/messages/" + ID + "/birth-date-approval", Allowed.SUPERVISOR),
            new Endpoint(HttpMethod.GET, "/api/messages/" + ID + "/payload", Allowed.SUPERVISOR),
            new Endpoint(HttpMethod.GET, "/api/messages/" + ID + "/patients", Allowed.SUPERVISOR),
            new Endpoint(HttpMethod.GET, "/api/patients?family=koss", Allowed.SUPERVISOR),
            new Endpoint(HttpMethod.GET, "/api/patients?identifier=a|b", Allowed.SUPERVISOR),
            new Endpoint(HttpMethod.GET, "/api/patients/1000", Allowed.SUPERVISOR),
            new Endpoint(HttpMethod.GET, "/api/patients/1000/lab-reports", Allowed.SUPERVISOR),
            new Endpoint(HttpMethod.GET, "/api/audit", Allowed.SUPERVISOR),
            new Endpoint(HttpMethod.GET, "/api/audit?event=LOGIN&actor=ada", Allowed.SUPERVISOR),
            // Nobody can change or remove an entry through CareBridge.
            new Endpoint(HttpMethod.POST, "/api/audit", Allowed.NOBODY),
            new Endpoint(HttpMethod.PUT, "/api/audit/1", Allowed.NOBODY),
            new Endpoint(HttpMethod.DELETE, "/api/audit/1", Allowed.NOBODY),
            new Endpoint(HttpMethod.DELETE, "/api/audit", Allowed.NOBODY),
            // The operator UI: its page and the files it loads, which hold no data.
            new Endpoint(HttpMethod.GET, "/", Allowed.EVERYBODY),
            new Endpoint(HttpMethod.GET, "/index.html", Allowed.EVERYBODY),
            new Endpoint(HttpMethod.GET, "/favicon.svg", Allowed.EVERYBODY),
            new Endpoint(HttpMethod.GET, "/assets/index-abc123.js", Allowed.EVERYBODY),
            new Endpoint(HttpMethod.GET, "/login", Allowed.EVERYBODY),
            new Endpoint(HttpMethod.GET, "/overview", Allowed.EVERYBODY),
            new Endpoint(HttpMethod.GET, "/messages", Allowed.EVERYBODY),
            new Endpoint(HttpMethod.GET, "/messages/" + ID, Allowed.EVERYBODY),
            new Endpoint(HttpMethod.GET, "/patients", Allowed.EVERYBODY),
            new Endpoint(HttpMethod.GET, "/patients/1000", Allowed.EVERYBODY),
            new Endpoint(HttpMethod.GET, "/audit", Allowed.EVERYBODY),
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

    @Autowired
    private TestSenderTokens.InMemory tokens;

    @Autowired
    private TestAuditTrail.InMemory audit;

    @MockitoBean
    private MessageStore messages;

    @MockitoBean
    private PatientDirectory patients;

    @MockitoBean
    private LabReportDirectory labReports;

    @MockitoBean
    private SystemMonitor monitor;

    @BeforeEach
    void answerSearches() {
        when(patients.findByFamilyName(any())).thenReturn(new PatientMatches(List.of(), false));
        when(patients.findByIdentifier(any())).thenReturn(new PatientMatches(List.of(), false));
    }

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
        } else if (endpoint.allowed() == Allowed.SENDER) {
            assertRefusedWithoutToken(answer);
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
        var answer = http.perform(send(endpoint).session(loggedIn(role))).andReturn().getResponse();

        if (endpoint.allowed() == Allowed.SENDER) {
            // The session is not even read there, so the user counts as nobody, not as a user with the wrong role.
            assertRefusedWithoutToken(answer);
        } else if (endpoint.allowed().includes(role)) {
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
    void refusesAnApprovalWithoutACsrfToken() throws Exception {
        http.perform(request(HttpMethod.POST, "/api/messages/{id}/birth-date-approval", ID)
                        .with(user("ada").roles("SUPERVISOR")))
                .andExpect(status().isForbidden())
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
    void acceptsHl7WithTheRightTokenAndNothingElse() throws Exception {
        String token = tokens.create(newSenderName(), "hospital-a");

        // No login, no session and no CSRF token: senders are not people with a browser.
        var answer = http.perform(hl7().header("Authorization", "Bearer " + token)).andReturn().getResponse();

        assertThat(answer.getStatus()).isEqualTo(202);
        assertThat(answer.getCookie("JSESSIONID")).isNull();
        assertThat(answer.getCookie("XSRF-TOKEN")).isNull();
    }

    @Test
    void readsTheNameOfTheSchemeWithoutRegardToCase() throws Exception {
        String token = tokens.create(newSenderName(), "hospital-a");

        // RFC 9110, section 11.1.
        assertThat(http.perform(hl7().header("Authorization", "bearer " + token)).andReturn().getResponse()
                .getStatus()).isEqualTo(202);
    }

    @Test
    void refusesHl7WithoutAToken() throws Exception {
        assertRefusedWithoutToken(http.perform(hl7()).andReturn().getResponse());
        // Another scheme counts as no token at all.
        assertRefusedWithoutToken(http.perform(hl7().header("Authorization", "Basic c29tZW9uZTpzZWNyZXQ="))
                .andReturn().getResponse());
    }

    /** Who was refused, and why. Never the token, not even a wrong one. */
    @Test
    void recordsRefusedSenders() throws Exception {
        String real = tokens.create(newSenderName(), "hospital-a");
        String guessed = real.substring(0, real.length() - 1) + (real.endsWith("A") ? "B" : "A");
        audit.clear();

        http.perform(hl7());
        http.perform(hl7().header("Authorization", "Bearer " + guessed));

        assertThat(audit.recorded()).containsExactly(
                AuditRecord.refusedMessage(Actor.unknown(), Refusal.NO_TOKEN),
                AuditRecord.refusedMessage(Actor.unknown(), Refusal.INVALID_TOKEN));
        assertThat(audit.recorded().toString()).doesNotContain(guessed, real.substring(4, 20));
    }

    @Test
    void refusesHl7WithATokenThatNobodyWasGiven() throws Exception {
        String real = tokens.create(newSenderName(), "hospital-a");
        // Well formed, but one character away from a real one.
        String guessed = real.substring(0, real.length() - 1) + (real.endsWith("A") ? "B" : "A");

        for (String token : List.of(guessed, "not-a-token", "")) {
            assertRefusedAsInvalid(http.perform(hl7().header("Authorization", "Bearer " + token))
                    .andReturn().getResponse());
        }
    }

    @Test
    void refusesHl7WithARevokedTokenAtOnce() throws Exception {
        String name = newSenderName();
        String token = tokens.create(name, "hospital-a");
        assertThat(http.perform(hl7().header("Authorization", "Bearer " + token)).andReturn().getResponse()
                .getStatus()).isEqualTo(202);

        tokens.revokeToken(name);

        assertRefusedAsInvalid(http.perform(hl7().header("Authorization", "Bearer " + token))
                .andReturn().getResponse());
    }

    @Test
    void refusesHl7WithATokenForAnotherSource() throws Exception {
        String token = tokens.create(newSenderName(), "hospital-a-lab");

        http.perform(hl7().header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string("WWW-Authenticate",
                        "Bearer realm=\"CareBridge\", error=\"insufficient_scope\""));
    }

    @Test
    void refusesHl7WithASessionButNoToken() throws Exception {
        // A supervisor's session and a valid CSRF token, as the operator UI would send them.
        assertRefusedWithoutToken(http.perform(hl7().session(loggedIn(Role.SUPERVISOR)).with(uiCsrfToken()))
                .andReturn().getResponse());
    }

    @Test
    void acceptsASenderTokenNowhereElse() throws Exception {
        String token = tokens.create(newSenderName(), "hospital-a");

        http.perform(request(HttpMethod.GET, "/api/messages").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value("You are not logged in, or your session has ended"));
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

    private static void assertRefusedWithoutToken(MockHttpServletResponse answer) throws Exception {
        assertThat(answer.getStatus()).isEqualTo(401);
        assertThat(answer.getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        assertThat(answer.getContentAsString()).contains(NO_TOKEN);
        // RFC 6750, section 3.1: no error code when the request had no token at all.
        assertThat(answer.getHeader("WWW-Authenticate")).isEqualTo("Bearer realm=\"CareBridge\"");
        assertThat(answer.getCookie("XSRF-TOKEN")).isNull();
    }

    private static void assertRefusedAsInvalid(MockHttpServletResponse answer) throws Exception {
        assertThat(answer.getStatus()).isEqualTo(401);
        assertThat(answer.getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        assertThat(answer.getContentAsString()).contains(INVALID_TOKEN);
        assertThat(answer.getHeader("WWW-Authenticate"))
                .isEqualTo("Bearer realm=\"CareBridge\", error=\"invalid_token\"");
    }

    /** What the login keeps in the session, as the operator UI's cookie would find it. */
    private static MockHttpSession loggedIn(Role role) {
        var session = new MockHttpSession();
        session.setAttribute(SPRING_SECURITY_CONTEXT_KEY, new SecurityContextImpl(
                UsernamePasswordAuthenticationToken.authenticated("someone", null,
                        List.of(new SimpleGrantedAuthority(SecurityConfiguration.ROLE_PREFIX + role.name())))));
        return session;
    }

    private static String newSenderName() {
        return "sender-" + SENDERS.incrementAndGet();
    }

    private static MockHttpServletRequestBuilder hl7() {
        return request(HttpMethod.POST, HL7).contentType("application/hl7-v2").content(FROM_HOSPITAL_A);
    }

    private static MockHttpServletRequestBuilder send(Endpoint endpoint) {
        if (endpoint.allowed() == Allowed.SENDER) {
            return hl7();
        }
        var request = request(endpoint.method(), endpoint.path());
        // With a valid token, so that only the rules for the role are tested here.
        return endpoint.method() == HttpMethod.GET ? request : request.with(uiCsrfToken());
    }
}
