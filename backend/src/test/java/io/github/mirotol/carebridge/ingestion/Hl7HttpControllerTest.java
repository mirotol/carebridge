package io.github.mirotol.carebridge.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import io.github.mirotol.carebridge.audit.Actor;
import io.github.mirotol.carebridge.audit.AuditEvent;
import io.github.mirotol.carebridge.audit.TestAuditTrail;
import io.github.mirotol.carebridge.hl7.MessageParser;
import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageStatus;
import io.github.mirotol.carebridge.security.SecurityConfiguration;
import io.github.mirotol.carebridge.security.TestSenderTokens;

@WebMvcTest(Hl7HttpController.class)
// A sender token, and no login or CSRF token: senders are not people with a browser. Who gets in at all is in
// AccessRulesTest; this is about what the controller does with a sender that got in.
@Import({SecurityConfiguration.class, TestSenderTokens.class, TestAuditTrail.class, MessageParser.class})
class Hl7HttpControllerTest {

    /** The sources are those in application.yaml. */
    private static final String HOSPITAL_A =
            "MSH|^~\\&|ADT1|HOSP_A|CAREBRIDGE|CB|20261219083000||ADT^A01^ADT_A01|MSG1|P|2.5.1\r"
                    + "PID|1||12345^^^HOSP_A^MR||Example^Ada\r";
    private static final String LABORATORY =
            "MSH|^~\\&|LAB1|HOSP_A|CAREBRIDGE|CB|20261219083000||ORU^R01^ORU_R01|L1|P|2.5.1\r"
                    + "PID|1||12345^^^HOSP_A^MR||Example^Ada\r";

    @Autowired
    private MockMvc http;

    @Autowired
    private TestSenderTokens.InMemory tokens;

    @MockitoBean
    private MessageIntake intake;

    @Autowired
    private TestAuditTrail.InMemory audit;

    /** A new name for each token, because the store lives as long as the application of the test. */
    private static final AtomicInteger SENDERS = new AtomicInteger();

    private String token;

    @BeforeEach
    void createSender() {
        token = tokens.create("engine-" + SENDERS.incrementAndGet(), "hospital-a");
        audit.clear();
    }

    private MockHttpServletRequestBuilder send(String message) {
        return send(message.getBytes(StandardCharsets.US_ASCII));
    }

    private MockHttpServletRequestBuilder send(byte[] message) {
        return post("/api/messages/hl7").contentType("application/hl7-v2").content(message)
                .header("Authorization", "Bearer " + token);
    }

    @ParameterizedTest
    @CsvSource({
            "RECEIVED, 202", "WAITING, 202", "SUCCEEDED, 201",
            "REJECTED, 422", "RETRY_PENDING, 202", "FAILED, 500"})
    void answersAccordingToTheOutcome(MessageStatus outcome, int expectedStatus) throws Exception {
        UUID id = UUID.randomUUID();
        when(intake.receive(any(), any())).thenReturn(message(id, outcome));

        http.perform(send(HOSPITAL_A))
                .andExpect(status().is(expectedStatus))
                .andExpect(header().string("Location", "/api/messages/" + id))
                .andExpect(jsonPath("$.status").value(outcome.name()));
    }

    @Test
    void answersAReusedControlIdWithAConflict() throws Exception {
        UUID first = UUID.randomUUID();
        when(intake.receive(any(), any())).thenReturn(new InboundMessage(
                UUID.randomUUID(), MessageStatus.REJECTED, Instant.EPOCH, null, "hospital-a", "MSG1", first, List.of()));

        http.perform(send(HOSPITAL_A))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.duplicateOf").value(first.toString()));
    }

    @Test
    void describesEachIssueOnce() throws Exception {
        var issue = MessageIssue.error(MessageIssue.Code.MISSING_VALUE, "PID-3", "There is no medical record number");
        when(intake.receive(any(), any())).thenReturn(new InboundMessage(
                UUID.randomUUID(), MessageStatus.REJECTED, Instant.EPOCH, null, null, null, null, List.of(issue)));

        http.perform(send(HOSPITAL_A))
                .andExpect(jsonPath("$.issues[0].severity").value("ERROR"))
                .andExpect(jsonPath("$.issues[0].location").value("PID-3"))
                .andExpect(jsonPath("$.issues[0].error").doesNotExist());
    }

    @Test
    void acceptsAMessageOfExactlyTheMaximumSize() throws Exception {
        when(intake.receive(any(), any())).thenReturn(message(UUID.randomUUID(), MessageStatus.RECEIVED));

        byte[] message = new byte[MessageIntake.MAX_MESSAGE_BYTES];
        byte[] header = HOSPITAL_A.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(header, 0, message, 0, header.length);

        http.perform(send(message)).andExpect(status().isAccepted());
    }

    @Test
    void refusesALargerMessageWithoutSavingIt() throws Exception {
        http.perform(send(new byte[MessageIntake.MAX_MESSAGE_BYTES + 1]))
                .andExpect(status().isContentTooLarge());
        verifyNoInteractions(intake);
    }

    @Test
    void refusesAnEmptyMessage() throws Exception {
        http.perform(send(new byte[0])).andExpect(status().isBadRequest());
        verifyNoInteractions(intake);
    }

    @Test
    void refusesOtherContentTypes() throws Exception {
        http.perform(send("{}").contentType("application/json"))
                .andExpect(status().isUnsupportedMediaType());
        verifyNoInteractions(intake);
    }

    @Test
    void refusesAMessageFromASourceThatTheTokenIsNotForWithoutSavingIt() throws Exception {
        var answer = http.perform(send(LABORATORY))
                .andExpect(status().isForbidden())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string("WWW-Authenticate",
                        "Bearer realm=\"CareBridge\", error=\"insufficient_scope\""))
                .andExpect(jsonPath("$.detail").value(containsString(
                        "may send only for hospital-a. The sending application and facility of this message "
                                + "(MSH-3 and MSH-4) are not one of them")))
                .andReturn().getResponse().getContentAsString();

        verifyNoInteractions(intake);
        // Nothing from the message, which may hold patient data.
        assertThat(answer).doesNotContain("LAB1", "12345", "Example", "Ada");
        assertThat(audit.recorded()).singleElement().satisfies(entry -> {
            assertThat(entry.event()).isEqualTo(AuditEvent.MESSAGE_REFUSED);
            assertThat(entry.actor()).isEqualTo(Actor.sender("engine-" + SENDERS.get()));
            assertThat(entry.detail()).isEqualTo("a source that the token may not send for");
            assertThat(entry.toString()).doesNotContain(token, "LAB1", "12345", "Example");
        });
    }

    @Test
    void refusesTheMessageEvenIfTheRefusalCannotBeRecorded() throws Exception {
        audit.breakIt();

        http.perform(send(LABORATORY)).andExpect(status().isForbidden());
        verifyNoInteractions(intake);
    }

    /** Saved with the message, by the name of the token. */
    @Test
    void passesOnWhoSentTheMessage() throws Exception {
        when(intake.receive(any(), any())).thenReturn(message(UUID.randomUUID(), MessageStatus.RECEIVED));

        http.perform(send(HOSPITAL_A)).andExpect(status().isAccepted());

        verify(intake).receive(any(), eq("engine-" + SENDERS.get()));
        // Accepted messages are not in the audit trail: the message says who sent it.
        assertThat(audit.recorded()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(delimiter = ';', value = {
            // Not a configured source at all.
            "MSH|^~\\&|ADT9|HOSP_Z|CAREBRIDGE|CB|20261219083000||ADT^A01|M|P|2.5.1",
            // The application of hospital-a, at another facility.
            "MSH|^~\\&|ADT1|HOSP_B|CAREBRIDGE|CB|20261219083000||ADT^A01|M|P|2.5.1",
            // Nobody can tell whose this is.
            "PID|1||12345^^^HOSP_A^MR||Example^Ada"})
    void refusesAMessageThatNamesNoSourceOfTheToken(String message) throws Exception {
        http.perform(send(message)).andExpect(status().isForbidden());
        verifyNoInteractions(intake);
    }

    @Test
    void takesAMessageFromAnyOfTheSourcesOfTheToken() throws Exception {
        token = tokens.create("engine-" + SENDERS.incrementAndGet(), "hospital-a", "hospital-a-lab");
        when(intake.receive(any(), any())).thenReturn(message(UUID.randomUUID(), MessageStatus.RECEIVED));

        http.perform(send(HOSPITAL_A)).andExpect(status().isAccepted());
        http.perform(send(LABORATORY)).andExpect(status().isAccepted());
    }

    private static InboundMessage message(UUID id, MessageStatus status) {
        return new InboundMessage(id, status, Instant.EPOCH, null, null, null, null, List.of());
    }
}
