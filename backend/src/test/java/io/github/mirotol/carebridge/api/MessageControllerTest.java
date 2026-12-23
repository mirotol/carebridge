package io.github.mirotol.carebridge.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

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
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import io.github.mirotol.carebridge.audit.AuditRecord;
import io.github.mirotol.carebridge.audit.AuditEvent;
import io.github.mirotol.carebridge.audit.Actor;
import io.github.mirotol.carebridge.audit.TestAuditTrail;
import io.github.mirotol.carebridge.fhir.FhirServerException;
import io.github.mirotol.carebridge.fhir.PatientDirectory;
import io.github.mirotol.carebridge.fhir.PatientIdentifier;
import io.github.mirotol.carebridge.fhir.PatientMatches;
import io.github.mirotol.carebridge.fhir.PatientSummary;
import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageCursor;
import io.github.mirotol.carebridge.messaging.MessageFilter;
import io.github.mirotol.carebridge.messaging.MessageFilter.Sender;
import io.github.mirotol.carebridge.messaging.MessagePage;
import io.github.mirotol.carebridge.messaging.MessageStatus;
import io.github.mirotol.carebridge.messaging.MessageStore;
import io.github.mirotol.carebridge.messaging.MessageType;
import io.github.mirotol.carebridge.security.SecurityConfiguration;
import io.github.mirotol.carebridge.security.TestSenderTokens;

@WebMvcTest(MessageController.class)
@Import({SecurityConfiguration.class, TestSenderTokens.class, TestAuditTrail.class})
// Who may call what is in AccessRulesTest. Here, somebody who may call everything.
@WithMockUser(roles = "SUPERVISOR")
@ExtendWith(OutputCaptureExtension.class)
class MessageControllerTest {

    private static final UUID ID = UUID.fromString("3f0c1a52-7c1e-4b7a-9f0e-2d6b8a1c4e5f");
    private static final Instant RECEIVED_AT = Instant.parse("2026-12-19T08:30:00.123456Z");
    private static final InboundMessage MESSAGE = new InboundMessage(
            ID, MessageStatus.SUCCEEDED, RECEIVED_AT, MessageType.ADMISSION, "hospital-a", "MSG00001", null, List.of());
    private static final PatientIdentifier MRN = new PatientIdentifier("https://hospital-a.example/mrn", "12345");

    @Autowired
    private MockMvc http;

    @MockitoBean
    private MessageStore messages;

    @MockitoBean
    private PatientDirectory patients;

    @Autowired
    private TestAuditTrail.InMemory audit;

    @Test
    void listsTheNewestMessagesWhenNothingElseIsAskedFor() throws Exception {
        when(messages.findPage(MessageFilter.NONE, null, 50)).thenReturn(new MessagePage(List.of(MESSAGE), null));

        http.perform(get("/api/messages"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages[0].id").value(ID.toString()))
                .andExpect(jsonPath("$.messages[0].status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.messages[0].type").value("ADMISSION"))
                // Present and null, so that a client can tell the last page from a missing field.
                .andExpect(content().string(containsString("\"nextCursor\":null")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"status=FAILED,REJECTED", "status=FAILED&status=REJECTED"})
    void passesOnTheFiltersAndTheCursor(String statuses) throws Exception {
        var cursor = new MessageCursor(RECEIVED_AT, ID);
        when(messages.findPage(new MessageFilter(
                Set.of(MessageStatus.FAILED, MessageStatus.REJECTED), true, new Sender.Source("hospital-a")), cursor, 100))
                .thenReturn(new MessagePage(List.of(), "next"));

        http.perform(get("/api/messages?withWarnings=true&source=hospital-a&size=100&cursor=" + cursor + "&" + statuses))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nextCursor").value("next"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "source=hospital-a&unknownSource=true",
            "status=LOST",
            "status=FAILED,LOST",
            "status=FAILED,",
            "withWarnings=perhaps",
            "cursor=",
            "cursor=abc",
            "size=0",
            "size=-1",
            "size=101",
            "size=many"})
    void refusesAnUnclearList(String query) throws Exception {
        http.perform(get("/api/messages?" + query))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").isNotEmpty());
        verifyNoInteractions(messages);
    }

    @Test
    void showsTheOriginalWithoutLettingAnybodyKeepACopy() throws Exception {
        String original = "MSH|^~\\&|ADT1|HOSP_A|||||ADT^A01|MSG00001|P|2.5.1||||||8859/1\rPID|1||||M\u00fcller\r";
        when(messages.findPayload(ID)).thenReturn(Optional.of(original.getBytes(StandardCharsets.ISO_8859_1)));

        byte[] answer = http.perform(get("/api/messages/{id}/payload", ID))
                .andExpect(status().isOk())
                .andExpect(content().contentType("text/plain;charset=UTF-8"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn().getResponse().getContentAsByteArray();

        assertThat(new String(answer, StandardCharsets.UTF_8)).isEqualTo(original);
    }

    @Test
    void recordsWhoSawTheOriginalAndShowsItOnlyThen() throws Exception {
        when(messages.findPayload(ID)).thenReturn(Optional.of("MSH|^~\\&|ADT1|HOSP_A\rPID|1||12345".getBytes(
                StandardCharsets.US_ASCII)));
        audit.clear();

        http.perform(get("/api/messages/{id}/payload", ID)).andExpect(status().isOk());
        assertThat(audit.recorded()).containsExactly(
                AuditRecord.aboutMessage(AuditEvent.ORIGINAL_MESSAGE_VIEWED, Actor.user("user"), ID));

        audit.breakIt();
        String answer = http.perform(get("/api/messages/{id}/payload", ID))
                .andExpect(status().isInternalServerError())
                .andReturn().getResponse().getContentAsString();
        assertThat(answer).doesNotContain("PID", "12345");
        audit.clear();
    }

    @Test
    void showsEveryPatientWithTheRecordNumber() throws Exception {
        when(messages.find(ID)).thenReturn(Optional.of(MESSAGE));
        when(messages.findPatientKey(ID)).thenReturn(Optional.of(MRN.toString()));
        when(patients.findByIdentifier(MRN)).thenReturn(new PatientMatches(List.of(
                new PatientSummary("a", "Ada Example", "1970", null, List.of(MRN), List.of(), false, List.of()),
                new PatientSummary("b", "Bo Example", null, null, List.of(MRN), List.of(), false, List.of())), false));

        http.perform(get("/api/messages/{id}/patients", ID))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].resourceId").value("a"))
                .andExpect(jsonPath("$[1].resourceId").value("b"));
        // How many, not who.
        assertThat(audit.recorded()).contains(AuditRecord.patientsOfMessage(Actor.user("user"), ID, 2));
    }

    @Test
    void showsNobodyIfTheMessageHasNoUsableRecordNumber() throws Exception {
        when(messages.find(ID)).thenReturn(Optional.of(MESSAGE));
        when(messages.findPatientKey(ID)).thenReturn(Optional.empty());

        http.perform(get("/api/messages/{id}/patients", ID))
                .andExpect(status().isOk())
                .andExpect(content().json("[]"));
        verifyNoInteractions(patients);
    }

    @Test
    void reportsAnUnavailableFhirServerWithoutPatientData(CapturedOutput output) throws Exception {
        FhirServerException failure = mock();
        when(failure.getMessage()).thenReturn("The FHIR server answered with HTTP 500");
        when(messages.find(ID)).thenReturn(Optional.of(MESSAGE));
        when(messages.findPatientKey(ID)).thenReturn(Optional.of(MRN.toString()));
        when(patients.findByIdentifier(any())).thenThrow(failure);

        http.perform(get("/api/messages/{id}/patients", ID))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.detail").value("The FHIR server did not complete the request"));

        assertThat(output).contains("The FHIR server answered with HTTP 500").doesNotContain(MRN.value());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "/attempts", "/payload", "/patients"})
    void doesNotKnowAMessageThatWasNeverSent(String path) throws Exception {
        http.perform(get("/api/messages/" + ID + path))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("No message has this ID"));
    }
}
