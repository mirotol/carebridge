package io.github.mirotol.carebridge.ingestion;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import io.github.mirotol.carebridge.audit.Actor;
import io.github.mirotol.carebridge.audit.TestAuditTrail;
import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageStatus;
import io.github.mirotol.carebridge.messaging.RestartRefusedException;
import io.github.mirotol.carebridge.security.SecurityConfiguration;
import io.github.mirotol.carebridge.security.TestSenderTokens;

@WebMvcTest(BirthDateApprovalController.class)
@Import({SecurityConfiguration.class, TestSenderTokens.class, TestAuditTrail.class})
// Who may call what is in AccessRulesTest. Only a supervisor may approve.
@WithMockUser(username = "sam", roles = "SUPERVISOR")
class BirthDateApprovalControllerTest {

    private static final UUID ID = UUID.randomUUID();
    private static final String PATH = "/api/messages/{id}/birth-date-approval";

    @Autowired
    private MockMvc http;

    @MockitoBean
    private BirthDateApproval approval;

    @Test
    void showsHowTheApprovedAttemptWentAndWhoApprovedIt() throws Exception {
        when(approval.approve(ID, Actor.user("sam"))).thenReturn(Optional.of(new InboundMessage(
                ID, MessageStatus.SUCCEEDED, Instant.EPOCH, null, "hospital-a", "MSG1", null, List.of())));

        http.perform(post(PATH, ID).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"));
    }

    @Test
    void explainsARefusal() throws Exception {
        when(approval.approve(eq(ID), any())).thenThrow(new RestartRefusedException("the reason"));

        http.perform(post(PATH, ID).with(csrf()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("the reason"));
    }

    @Test
    void doesNotKnowTheMessage() throws Exception {
        when(approval.approve(eq(ID), any())).thenReturn(Optional.empty());

        http.perform(post(PATH, ID).with(csrf())).andExpect(status().isNotFound());
    }
}
