package io.github.mirotol.carebridge.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import io.github.mirotol.carebridge.audit.Actor;
import io.github.mirotol.carebridge.audit.ActorType;
import io.github.mirotol.carebridge.audit.AuditEntry;
import io.github.mirotol.carebridge.audit.AuditEvent;
import io.github.mirotol.carebridge.audit.AuditPage;
import io.github.mirotol.carebridge.audit.AuditQuery;
import io.github.mirotol.carebridge.audit.AuditRecord;
import io.github.mirotol.carebridge.audit.AuditTrail;
import io.github.mirotol.carebridge.audit.AuditUnavailableException;
import io.github.mirotol.carebridge.security.SecurityConfiguration;
import io.github.mirotol.carebridge.security.TestSenderTokens;

@WebMvcTest(AuditController.class)
@Import({SecurityConfiguration.class, TestSenderTokens.class})
// Who may call what is in AccessRulesTest. The audit trail is for supervisors.
@WithMockUser(username = "sue", roles = "SUPERVISOR")
class AuditControllerTest {

    private static final UUID MESSAGE = UUID.randomUUID();

    @Autowired
    private MockMvc http;

    @MockitoBean
    private AuditTrail audit;

    @Test
    void listsTheNewestEntriesAndRecordsTheReadingFirst() throws Exception {
        when(audit.findPage(any())).thenReturn(new AuditPage(List.of(new AuditEntry(7, Instant.parse(
                "2026-12-21T08:00:00Z"), AuditEvent.ORIGINAL_MESSAGE_VIEWED, ActorType.USER, "ada", MESSAGE, null,
                null, null, null, null)), "7"));

        http.perform(get("/api/audit"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.entries[0].id").value(7))
                .andExpect(jsonPath("$.entries[0].event").value("ORIGINAL_MESSAGE_VIEWED"))
                .andExpect(jsonPath("$.entries[0].actorName").value("ada"))
                .andExpect(jsonPath("$.entries[0].messageId").value(MESSAGE.toString()))
                .andExpect(jsonPath("$.nextCursor").value("7"));

        var order = inOrder(audit);
        order.verify(audit).record(AuditRecord.of(AuditEvent.AUDIT_TRAIL_READ, Actor.user("sue")));
        order.verify(audit).findPage(new AuditQuery(Set.of(), null, null, null, null, 50));
    }

    @Test
    void passesOnTheFilters() throws Exception {
        when(audit.findPage(any())).thenReturn(new AuditPage(List.of(), null));

        http.perform(get("/api/audit").param("event", "LOGIN,LOGIN_FAILED").param("actor", " Ada ")
                        .param("from", "2026-12-21T00:00:00Z").param("to", "2026-12-22T00:00:00Z")
                        .param("cursor", "41").param("size", "10"))
                .andExpect(status().isOk());

        verify(audit).findPage(new AuditQuery(Set.of(AuditEvent.LOGIN, AuditEvent.LOGIN_FAILED), "Ada",
                Instant.parse("2026-12-21T00:00:00Z"), Instant.parse("2026-12-22T00:00:00Z"), 41L, 10));
    }

    @ParameterizedTest
    @ValueSource(strings = {"event=LOGIN,", "event=NOTHING", "size=0", "size=101", "cursor=abc", "cursor=-1",
            "from=yesterday", "from=2026-12-22T00:00:00Z&to=2026-12-21T00:00:00Z"})
    void refusesAnUnclearRequest(String query) throws Exception {
        http.perform(get("/api/audit?" + query)).andExpect(status().isBadRequest());
    }

    /** The reading of the audit trail is recorded too, so it is not shown without that. */
    @Test
    void showsNothingIfTheReadingCannotBeRecorded() throws Exception {
        doThrow(new AuditUnavailableException(new IllegalStateException())).when(audit).record(any());

        http.perform(get("/api/audit")).andExpect(status().isInternalServerError());
        verify(audit, never()).findPage(any());
    }
}
