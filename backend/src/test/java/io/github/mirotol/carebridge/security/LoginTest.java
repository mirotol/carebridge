package io.github.mirotol.carebridge.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static io.github.mirotol.carebridge.security.UiCsrfToken.uiCsrfToken;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import io.github.mirotol.carebridge.audit.Actor;
import io.github.mirotol.carebridge.audit.AuditEvent;
import io.github.mirotol.carebridge.audit.AuditRecord;
import io.github.mirotol.carebridge.audit.TestAuditTrail;
import jakarta.servlet.http.Cookie;

@WebMvcTest(SessionController.class)
@Import({SecurityConfiguration.class, AccountUserDetailsService.class, TestSenderTokens.class, TestAuditTrail.class})
@ExtendWith(OutputCaptureExtension.class)
class LoginTest {

    private static final String PASSWORD = "correct horse battery staple";
    private static final String HASH = Passwords.encoder().encode(PASSWORD);
    private static final String WRONG = "The user name or password is wrong";

    @Autowired
    private MockMvc http;

    @MockitoBean
    private UserAccounts accounts;

    @Autowired
    private TestAuditTrail.InMemory audit;

    @BeforeEach
    void knowAda() {
        audit.clear();
        // "disabled" exists, but cannot log in.
        when(accounts.exists(anyString())).thenAnswer(call -> List.of("ada", "disabled").contains(call.getArgument(0)));
        when(accounts.findLogin(anyString())).thenReturn(Optional.empty());
        when(accounts.findLogin("ada")).thenReturn(Optional.of(new UserAccounts.Login("ada", HASH, Role.SUPERVISOR)));
    }

    private static MockHttpServletRequestBuilder login(String userName, String password) {
        return post("/api/login").param("username", userName).param("password", password).with(uiCsrfToken());
    }

    @Test
    void logsInWithTheRightPasswordAndAnswersWithoutARedirect() throws Exception {
        http.perform(login("ada", PASSWORD))
                .andExpect(status().isNoContent())
                .andExpect(header().doesNotExist("Location"))
                .andExpect(authenticated().withUsername("ada").withRoles("SUPERVISOR"));
    }

    @Test
    void findsAUserWhoTypesTheirNameWithCapitals() throws Exception {
        http.perform(login(" Ada ", PASSWORD))
                .andExpect(authenticated().withUsername("ada"));
    }

    /** A disabled user is not found either, so all three look the same. */
    @ParameterizedTest
    @ValueSource(strings = {"ada|not the password", "nobody|" + PASSWORD, "disabled|" + PASSWORD})
    void givesTheSameAnswerForAWrongPasswordAnUnknownUserAndADisabledOne(String attempt) throws Exception {
        String[] parts = attempt.split("\\|");

        http.perform(login(parts[0], parts[1]))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value(WRONG))
                .andExpect(header().doesNotExist("Location"))
                .andExpect(unauthenticated());
    }

    @Test
    void refusesALoginWithoutACsrfToken() throws Exception {
        // Otherwise another site could log the browser in as somebody else.
        http.perform(post("/api/login").param("username", "ada").param("password", PASSWORD))
                .andExpect(status().isForbidden())
                .andExpect(unauthenticated());
    }

    @Test
    void neverWritesThePasswordToTheLog(CapturedOutput output) throws Exception {
        http.perform(login("ada", PASSWORD));
        http.perform(login("ada", "a wrong one, also secret"));

        assertThat(output).doesNotContain(PASSWORD).doesNotContain("a wrong one");
    }

    @Test
    void givesTheSessionANewIdAtLogin() throws Exception {
        // Somebody who got the browser to use this ID before the login cannot use it afterwards.
        var planted = new MockHttpSession(null, "planted-by-somebody-else");

        var session = http.perform(post("/api/login").session(planted).with(uiCsrfToken())
                        .with(request -> {
                            // As if the browser had sent the ID, as a cookie.
                            request.setRequestedSessionIdValid(true);
                            return request;
                        })
                        .param("username", "ada").param("password", PASSWORD))
                .andExpect(authenticated())
                .andReturn().getRequest().getSession(false);

        assertThat(session).isNotNull();
        assertThat(session.getId()).isNotEqualTo("planted-by-somebody-else");
    }

    @Test
    void tellsTheUiWhoIsLoggedInAndWhenTheSessionEnds() throws Exception {
        http.perform(get("/api/session").with(user("ada").roles("OPERATOR")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userName").value("ada"))
                .andExpect(jsonPath("$.role").value("OPERATOR"))
                // 15 minutes, from application.yaml.
                .andExpect(jsonPath("$.idleTimeoutSeconds").value(900));
    }

    @Test
    void logsOutAndEndsTheSession() throws Exception {
        var session = (MockHttpSession) http.perform(login("ada", PASSWORD))
                .andReturn().getRequest().getSession(false);
        http.perform(get("/api/session").session(session)).andExpect(status().isOk());

        http.perform(post("/api/logout").session(session).with(uiCsrfToken()))
                .andExpect(status().isNoContent())
                .andExpect(header().doesNotExist("Location"))
                .andExpect(unauthenticated());

        assertThat(session.isInvalid()).isTrue();
    }

    @Test
    void recordsLoginsAndLogouts() throws Exception {
        var session = (MockHttpSession) http.perform(login("Ada", PASSWORD)).andReturn().getRequest().getSession(false);
        http.perform(post("/api/logout").session(session).with(uiCsrfToken()));

        assertThat(audit.recorded()).containsExactly(
                AuditRecord.of(AuditEvent.LOGIN, Actor.user("ada")),
                AuditRecord.of(AuditEvent.LOGOUT, Actor.user("ada")));
    }

    /**
     * A name that no user has may be a password typed into the wrong field, so it is never recorded. A user who
     * exists is named, a disabled one too.
     */
    @Test
    void namesTheUserOfAFailedLoginOnlyIfTheyExist() throws Exception {
        http.perform(login("ada", "not the password"));
        http.perform(login("disabled", PASSWORD));
        http.perform(login(PASSWORD, PASSWORD));
        http.perform(login("nobody", PASSWORD));

        assertThat(audit.recorded()).containsExactly(
                AuditRecord.of(AuditEvent.LOGIN_FAILED, Actor.user("ada")),
                AuditRecord.of(AuditEvent.LOGIN_FAILED, Actor.user("disabled")),
                AuditRecord.of(AuditEvent.LOGIN_FAILED, Actor.unknown()),
                AuditRecord.of(AuditEvent.LOGIN_FAILED, Actor.unknown()));
        assertThat(audit.recorded().toString()).doesNotContain(PASSWORD, "nobody");
    }

    /** Refusing would lock everybody out whenever the audit trail cannot be written. */
    @Test
    void logsInEvenIfTheLoginCannotBeRecorded(CapturedOutput output) throws Exception {
        audit.breakIt();

        http.perform(login("ada", PASSWORD)).andExpect(status().isNoContent()).andExpect(authenticated());
        http.perform(login("ada", "not the password")).andExpect(status().isUnauthorized());
        assertThat(output).contains("Could not add LOGIN to the audit trail", "Could not add LOGIN_FAILED to the audit "
                + "trail").doesNotContain(PASSWORD);
    }

    /**
     * Spring Security throws the token away at login and logout, so that a token from before cannot be used after.
     * The UI has to get a new one, and a request to /api/session gives it one.
     */
    @Test
    void replacesTheCsrfTokenAtLoginAndAtLogout() throws Exception {
        var login = http.perform(login("ada", PASSWORD)).andReturn();
        assertThat(lastCsrfCookie(login.getResponse())).isNotEqualTo("a-token-that-the-server-gave-out");
        var session = (MockHttpSession) login.getRequest().getSession(false);

        var logout = http.perform(post("/api/logout").session(session).with(uiCsrfToken())).andReturn();
        assertThat(lastCsrfCookie(logout.getResponse())).isEmpty();

        var next = http.perform(get("/api/session")).andReturn();
        assertThat(lastCsrfCookie(next.getResponse())).isNotBlank().isNotEqualTo("a-token-that-the-server-gave-out");
    }

    /** The browser keeps the last value that an answer sets. Empty means that the cookie is deleted. */
    private static String lastCsrfCookie(MockHttpServletResponse response) {
        return Arrays.stream(response.getCookies())
                .filter(cookie -> cookie.getName().equals("XSRF-TOKEN"))
                .reduce((first, second) -> second)
                .map(Cookie::getValue)
                .orElseThrow(() -> new AssertionError("No XSRF-TOKEN cookie"));
    }

    @Test
    void refusesALogoutWithoutACsrfToken() throws Exception {
        // Otherwise another site could log the user out.
        http.perform(post("/api/logout").with(user("ada").roles("OPERATOR"))).andExpect(status().isForbidden());
        http.perform(post("/api/logout").with(user("ada").roles("OPERATOR")).with(uiCsrfToken()))
                .andExpect(status().isNoContent());
    }
}
