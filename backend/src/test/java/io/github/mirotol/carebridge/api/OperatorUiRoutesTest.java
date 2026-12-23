package io.github.mirotol.carebridge.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import io.github.mirotol.carebridge.audit.TestAuditTrail;
import io.github.mirotol.carebridge.fhir.PatientDirectory;
import io.github.mirotol.carebridge.messaging.MessageStore;
import io.github.mirotol.carebridge.security.SecurityConfiguration;
import io.github.mirotol.carebridge.security.TestSenderTokens;

@WebMvcTest(MessageController.class)
@Import({SecurityConfiguration.class, TestSenderTokens.class, TestAuditTrail.class})
class OperatorUiRoutesTest {

    @Autowired
    private MockMvc http;

    @MockitoBean
    private MessageStore messages;

    @MockitoBean
    private PatientDirectory patients;

    @ParameterizedTest
    @ValueSource(strings = {
            "/login",
            "/overview",
            "/messages",
            "/messages?show=needs-attention",
            "/messages/3f0c1a52-7c1e-4b7a-9f0e-2d6b8a1c4e5f",
            // The UI says that there is no such message, which is better than an error as JSON.
            "/messages/not-an-id",
            "/patients",
            "/patients/73ce888a-1c46-3680-1655-5a982efc222d"})
    // Without a login, because the page holds no data and shows the login itself.
    void opensTheOperatorUi(String path) throws Exception {
        http.perform(get(path).accept(MediaType.TEXT_HTML))
                .andExpect(status().isOk())
                .andExpect(forwardedUrl("/index.html"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api", "/api/nothing", "/api/messages/3f0c1a52-7c1e-4b7a-9f0e-2d6b8a1c4e5f/nothing", "/nothing"})
    // Refused like every address that has no rule, so that nobody can tell an unknown one from one that is closed.
    @WithMockUser(roles = "SUPERVISOR")
    void refusesAnUnknownPathAndNeverAnswersWithThePage(String path) throws Exception {
        http.perform(get(path).accept(MediaType.TEXT_HTML, MediaType.ALL))
                .andExpect(status().isForbidden())
                .andExpect(forwardedUrl(null))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }
}
