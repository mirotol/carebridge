package io.github.mirotol.carebridge.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import io.github.mirotol.carebridge.fhir.AdmissionWriter;
import io.github.mirotol.carebridge.fhir.FhirServerException;
import io.github.mirotol.carebridge.fhir.InvalidResourceException;
import io.github.mirotol.carebridge.hl7.Admission;
import io.github.mirotol.carebridge.hl7.AdmissionParser;
import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.hl7.FieldValue.Absent;
import io.github.mirotol.carebridge.hl7.FieldValue.Present;
import io.github.mirotol.carebridge.hl7.ParsedMessage;
import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageIssue.Code;
import io.github.mirotol.carebridge.messaging.MessageStatus;
import io.github.mirotol.carebridge.messaging.MessageStore;

class MessageIntakeTest {

    private static final UUID ID = UUID.randomUUID();
    private static final byte[] PAYLOAD = {1};
    private static final MessageIssue WARNING = MessageIssue.warning(Code.UNKNOWN_CODE, "PV1-4", "unknown type");

    private final MessageStore messages = mock();
    private final AdmissionParser parser = mock();
    private final AdmissionWriter writer = mock();
    private final MessageIntake intake = new MessageIntake(messages, parser, writer);

    @BeforeEach
    void parsesAnAdmissionWithOneWarning() {
        var admission = new Admission(
                new AssignedIdentifier("https://a.example/mrn", "1"), new Absent<>(), new Absent<>(), new Absent<>(),
                new AssignedIdentifier("https://a.example/visit", "2"), "I", new Present<>("X"), new Absent<>(),
                ZoneId.of("America/New_York"));
        when(messages.save(PAYLOAD)).thenReturn(message(MessageStatus.RECEIVED));
        when(parser.parse(PAYLOAD)).thenReturn(new ParsedMessage("hospital-a", "MSG1", admission, List.of()));
    }

    @Test
    void answersADuplicateWithTheFirstMessageAndWritesNothing() {
        var first = new InboundMessage(UUID.randomUUID(), MessageStatus.SUCCEEDED, Instant.EPOCH,
                "hospital-a", "MSG1", null, List.of(WARNING));
        when(messages.recordReading(any(), any(), any(), any())).thenReturn(new InboundMessage(
                ID, MessageStatus.DUPLICATE, Instant.EPOCH, "hospital-a", "MSG1", first.id(), List.of()));
        when(messages.find(first.id())).thenReturn(Optional.of(first));

        assertThat(intake.receive(PAYLOAD)).isEqualTo(first);
        verifyNoInteractions(writer);
    }

    @Test
    void keepsWarningsWhenItSucceeds() {
        isReadable();
        when(writer.write(any())).thenReturn(List.of());

        intake.receive(PAYLOAD);

        verify(messages).recordSuccess(ID, List.of(WARNING));
    }

    @Test
    void rejectsWhatTheWriterDoubts() {
        isReadable();
        var doubt = MessageIssue.error(Code.AMBIGUOUS_PATIENT, "PID-7", "another birth date");
        when(writer.write(any())).thenReturn(List.of(doubt));

        intake.receive(PAYLOAD);

        verify(messages).recordRejection(ID, List.of(WARNING, doubt));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void recordsWhetherAFailureOfTheServerMayPass(boolean temporary) {
        FhirServerException problem = mock();
        when(problem.isTemporary()).thenReturn(temporary);
        when(problem.getMessage()).thenReturn("HTTP status");

        recordsAFailure(problem, temporary, "HTTP status");
    }

    @Test
    void recordsThatAnInvalidResourceNeedsAPerson() {
        InvalidResourceException problem = mock();
        when(problem.getMessage()).thenReturn("not valid at Encounter.class");

        recordsAFailure(problem, false, "not valid at Encounter.class");
    }

    private void recordsAFailure(RuntimeException problem, boolean temporary, String reason) {
        isReadable();
        when(writer.write(any())).thenThrow(problem);

        intake.receive(PAYLOAD);

        ArgumentCaptor<List<MessageIssue>> issues = ArgumentCaptor.captor();
        verify(messages).recordFailure(eq(ID), eq(temporary), eq(reason), issues.capture());
        assertThat(issues.getValue()).extracting(MessageIssue::code)
                .containsExactly(Code.UNKNOWN_CODE, Code.NOT_WRITTEN);
    }

    private void isReadable() {
        when(messages.recordReading(any(), any(), any(), any())).thenReturn(message(MessageStatus.RECEIVED, WARNING));
    }

    private static InboundMessage message(MessageStatus status, MessageIssue... issues) {
        return new InboundMessage(ID, status, Instant.EPOCH, null, null, null, List.of(issues));
    }
}
