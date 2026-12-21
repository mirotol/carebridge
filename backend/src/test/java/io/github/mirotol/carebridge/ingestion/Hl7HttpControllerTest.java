package io.github.mirotol.carebridge.ingestion;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageStatus;
import io.github.mirotol.carebridge.security.SecurityConfiguration;

@WebMvcTest(Hl7HttpController.class)
// Nobody is logged in, and there is no CSRF token: senders are not people with a browser. Until M7 PR 2, anybody
// who reaches the address may send.
@Import(SecurityConfiguration.class)
class Hl7HttpControllerTest {

    @Autowired
    private MockMvc http;

    @MockitoBean
    private MessageIntake intake;

    @ParameterizedTest
    @CsvSource({
            "RECEIVED, 202", "WAITING, 202", "SUCCEEDED, 201",
            "REJECTED, 422", "RETRY_PENDING, 202", "FAILED, 500"})
    void answersAccordingToTheOutcome(MessageStatus outcome, int expectedStatus) throws Exception {
        UUID id = UUID.randomUUID();
        when(intake.receive(any())).thenReturn(message(id, outcome));

        http.perform(post("/api/messages/hl7").contentType("application/hl7-v2").content("MSH"))
                .andExpect(status().is(expectedStatus))
                .andExpect(header().string("Location", "/api/messages/" + id))
                .andExpect(jsonPath("$.status").value(outcome.name()));
    }

    @Test
    void answersAReusedControlIdWithAConflict() throws Exception {
        UUID first = UUID.randomUUID();
        when(intake.receive(any())).thenReturn(new InboundMessage(
                UUID.randomUUID(), MessageStatus.REJECTED, Instant.EPOCH, null, "hospital-a", "MSG1", first, List.of()));

        http.perform(post("/api/messages/hl7").contentType("application/hl7-v2").content("MSH"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.duplicateOf").value(first.toString()));
    }

    @Test
    void describesEachIssueOnce() throws Exception {
        var issue = MessageIssue.error(MessageIssue.Code.MISSING_VALUE, "PID-3", "There is no medical record number");
        when(intake.receive(any())).thenReturn(new InboundMessage(
                UUID.randomUUID(), MessageStatus.REJECTED, Instant.EPOCH, null, null, null, null, List.of(issue)));

        http.perform(post("/api/messages/hl7").contentType("application/hl7-v2").content("MSH"))
                .andExpect(jsonPath("$.issues[0].severity").value("ERROR"))
                .andExpect(jsonPath("$.issues[0].location").value("PID-3"))
                .andExpect(jsonPath("$.issues[0].error").doesNotExist());
    }

    @Test
    void acceptsAMessageOfExactlyTheMaximumSize() throws Exception {
        when(intake.receive(any())).thenReturn(message(UUID.randomUUID(), MessageStatus.RECEIVED));

        http.perform(post("/api/messages/hl7").contentType("application/hl7-v2")
                        .content(new byte[MessageIntake.MAX_MESSAGE_BYTES]))
                .andExpect(status().isAccepted());
    }

    @Test
    void refusesALargerMessageWithoutSavingIt() throws Exception {
        http.perform(post("/api/messages/hl7").contentType("application/hl7-v2")
                        .content(new byte[MessageIntake.MAX_MESSAGE_BYTES + 1]))
                .andExpect(status().isContentTooLarge());
        verifyNoInteractions(intake);
    }

    @Test
    void refusesAnEmptyMessage() throws Exception {
        http.perform(post("/api/messages/hl7").contentType("application/hl7-v2"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(intake);
    }

    @Test
    void refusesOtherContentTypes() throws Exception {
        http.perform(post("/api/messages/hl7").contentType("application/json").content("{}"))
                .andExpect(status().isUnsupportedMediaType());
        verifyNoInteractions(intake);
    }

    private static InboundMessage message(UUID id, MessageStatus status) {
        return new InboundMessage(id, status, Instant.EPOCH, null, null, null, null, List.of());
    }
}
