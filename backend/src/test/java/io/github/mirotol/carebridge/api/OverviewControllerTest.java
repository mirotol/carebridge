package io.github.mirotol.carebridge.api;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;

import io.github.mirotol.carebridge.audit.TestAuditTrail;
import io.github.mirotol.carebridge.fhir.FhirServerState;
import io.github.mirotol.carebridge.messaging.MessageCounts;
import io.github.mirotol.carebridge.messaging.QueueState;
import io.github.mirotol.carebridge.monitoring.SourceState;
import io.github.mirotol.carebridge.monitoring.SystemMonitor;
import io.github.mirotol.carebridge.monitoring.SystemOverview;
import io.github.mirotol.carebridge.security.SecurityConfiguration;
import io.github.mirotol.carebridge.security.TestSenderTokens;

@WebMvcTest(OverviewController.class)
@Import({SecurityConfiguration.class, TestSenderTokens.class, TestAuditTrail.class})
// Who may call what is in AccessRulesTest.
@WithMockUser(roles = "OPERATOR")
class OverviewControllerTest {

    private static final Instant NOW = Instant.parse("2026-12-23T12:00:00Z");

    @Autowired
    private MockMvc http;

    @MockitoBean
    private SystemMonitor monitor;

    /** Strict, so that nothing is added to it by accident. It must stay free of patient data. */
    @Test
    void saysWhetherEverythingWorks() throws Exception {
        when(monitor.look()).thenReturn(new SystemOverview(NOW,
                List.of(new SourceState("adt", NOW.minusSeconds(20_000), 14_400L, true,
                                new MessageCounts(1, 2, 3, 4, 5)),
                        new SourceState("lab", null, null, false, MessageCounts.NONE)),
                new MessageCounts(0, 6, 0, 0, 0), new QueueState(1, 2, 3, 4, NOW.minusSeconds(60)),
                new FhirServerState(false, NOW.minusSeconds(120))));

        http.perform(get("/api/overview"))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {
                          "asOf": "2026-12-23T12:00:00Z",
                          "sources": [
                            {"name": "adt", "lastReceivedAt": "2026-12-23T06:26:40Z", "silenceLimitSeconds": 14400,
                             "silent": true,
                             "lastDay": {"succeeded": 1, "rejected": 2, "failed": 3, "repeated": 4, "unfinished": 5}},
                            {"name": "lab", "lastReceivedAt": null, "silenceLimitSeconds": null, "silent": false,
                             "lastDay": {"succeeded": 0, "rejected": 0, "failed": 0, "repeated": 0, "unfinished": 0}}
                          ],
                          "unknownSource": {"succeeded": 0, "rejected": 6, "failed": 0, "repeated": 0, "unfinished": 0},
                          "queue": {"reading": 1, "retrying": 2, "waiting": 3, "overdue": 4,
                                    "oldestReceivedAt": "2026-12-23T11:59:00Z"},
                          "fhirServer": {"reachable": false, "since": "2026-12-23T11:58:00Z"}
                        }
                        """, JsonCompareMode.STRICT));
    }
}
