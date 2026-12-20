package io.github.mirotol.carebridge.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;

import io.github.mirotol.carebridge.fhir.AdmissionWriter;
import io.github.mirotol.carebridge.fhir.FhirServerException;
import io.github.mirotol.carebridge.fhir.InvalidResourceException;
import io.github.mirotol.carebridge.fhir.LabResultsWriter;
import io.github.mirotol.carebridge.fhir.UcumUnits;
import io.github.mirotol.carebridge.fhir.UnknownPatientException;
import io.github.mirotol.carebridge.hl7.Admission;
import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.hl7.FieldValue;
import io.github.mirotol.carebridge.hl7.FieldValue.Absent;
import io.github.mirotol.carebridge.hl7.FieldValue.Present;
import io.github.mirotol.carebridge.hl7.LabMessages;
import io.github.mirotol.carebridge.hl7.LabResults;
import io.github.mirotol.carebridge.hl7.MessageContent;
import io.github.mirotol.carebridge.hl7.MessageParser;
import io.github.mirotol.carebridge.hl7.ParsedMessage;
import io.github.mirotol.carebridge.messaging.Claim;
import io.github.mirotol.carebridge.messaging.ClaimLostException;
import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageIssue.Code;
import io.github.mirotol.carebridge.messaging.MessageStatus;
import io.github.mirotol.carebridge.messaging.MessageStore;
import io.github.mirotol.carebridge.messaging.MessageType;

class MessageProcessorTest {

    private static final UUID ID = UUID.randomUUID();
    private static final byte[] PAYLOAD =
            "MSH|^~\\&|ADT1|HOSP_A|||||ADT^A01|MSG1|P|2.5.1\r".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] LAB_PAYLOAD =
            "MSH|^~\\&|LAB1|HOSP_A|||||ORU^R01|MSG1|P|2.5.1\r".getBytes(StandardCharsets.US_ASCII);
    private static final Claim FIRST = new Claim(ID, 1, 0, PAYLOAD);
    private static final Claim LAST = new Claim(ID, 5, 0, PAYLOAD);
    private static final RetryProperties RETRY = new RetryProperties(
            Duration.ofSeconds(1), Duration.ofMinutes(5), Duration.ofSeconds(10), Duration.ofMinutes(15),
            LAST.attempt());
    private static final MessageIssue WARNING = MessageIssue.warning(Code.UNKNOWN_CODE, "PV1-4", "unknown type");

    private final MessageStore messages = mock();
    private final MessageParser parser = mock();
    private final AdmissionWriter writer = mock();
    private final LabResultsWriter labResultsWriter = mock();
    private final UcumUnits units = mock();
    private final MessageProcessor processor =
            new MessageProcessor(messages, parser, writer, labResultsWriter, units, RETRY);

    @BeforeEach
    void parsesAnAdmissionWithOneWarning() {
        parses(admission("I", new Absent<>()));
    }

    @Test
    void rejectsWhatCannotBeMappedAndNamesEveryFaultyField() {
        parses(admission("no such class", new Present<>("20260230")));
        when(messages.recordReading(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(message(MessageStatus.REJECTED));

        assertThat(processor.process(FIRST).status()).isEqualTo(MessageStatus.REJECTED);

        ArgumentCaptor<List<MessageIssue>> issues = ArgumentCaptor.captor();
        verify(messages).recordReading(eq(FIRST), eq(MessageType.ADMISSION), eq("hospital-a"), eq("MSG1"), any(), any(), issues.capture());
        assertThat(issues.getValue()).filteredOn(MessageIssue::isError).extracting(MessageIssue::location)
                .containsExactly("PV1-2", "PV1-44");
        verify(messages, never()).recordFailure(any(), anyBoolean(), any(), any());
        verifyNoInteractions(writer);
    }

    @Test
    void writesNothingIfTheMessageIsFinishedAfterReading() {
        when(messages.recordReading(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(message(MessageStatus.DUPLICATE));

        assertThat(processor.process(FIRST).status()).isEqualTo(MessageStatus.DUPLICATE);
        verifyNoInteractions(writer);
    }

    @Test
    void writesNothingWhileAnEarlierMessageForThePatientIsUnfinished() {
        when(messages.recordReading(
                eq(FIRST), eq(MessageType.ADMISSION), eq("hospital-a"), eq("MSG1"), eq("https://a.example/mrn|1"),
                eq(List.of("admission")), any()))
                .thenReturn(message(MessageStatus.WAITING));

        assertThat(processor.process(FIRST).status()).isEqualTo(MessageStatus.WAITING);
        verifyNoInteractions(writer);
    }

    @Test
    void writesAMessageThatIsWaitingForARetry() {
        when(messages.recordReading(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(message(MessageStatus.RETRY_PENDING));
        when(writer.write(any())).thenReturn(List.of());

        processor.process(new Claim(ID, 2, 0, PAYLOAD));

        verify(messages).recordSuccess(new Claim(ID, 2, 0, PAYLOAD), List.of());
    }

    @Test
    void keepsWarningsWhenItSucceeds() {
        isReadable();
        when(writer.write(any())).thenReturn(List.of());

        processor.process(FIRST);

        verify(messages).recordSuccess(FIRST, List.of(WARNING));
    }

    @Test
    void rejectsWhatTheWriterDoubts() {
        isReadable();
        var doubt = MessageIssue.error(Code.AMBIGUOUS_PATIENT, "PID-7", "another birth date");
        when(writer.write(any())).thenReturn(List.of(doubt));

        processor.process(FIRST);

        verify(messages).recordRejection(FIRST, List.of(WARNING, doubt));
    }

    @Test
    void triesAgainLaterAfterATemporaryFailure() {
        isReadable();
        failsWith(true);

        processor.process(FIRST);

        ArgumentCaptor<Duration> wait = ArgumentCaptor.captor();
        ArgumentCaptor<List<MessageIssue>> issues = ArgumentCaptor.captor();
        verify(messages).recordRetry(eq(FIRST), wait.capture(), eq("the reason"), issues.capture());
        assertThat(wait.getValue()).isBetween(Duration.ofSeconds(8), Duration.ofSeconds(12));
        assertThat(issues.getValue()).extracting(MessageIssue::code)
                .containsExactly(Code.UNKNOWN_CODE, Code.NOT_WRITTEN);
    }

    @Test
    void givesUpAfterTheLastAttempt() {
        isReadable();
        failsWith(true);

        processor.process(LAST);

        verify(messages).recordFailure(eq(LAST), eq(true), eq("the reason"), any());
    }

    @Test
    void hasAllItsAttemptsAgainAfterARestart() {
        isReadable();
        failsWith(true);
        var restarted = new Claim(ID, LAST.attempt() + 1, LAST.attempt(), PAYLOAD);

        processor.process(restarted);

        ArgumentCaptor<Duration> wait = ArgumentCaptor.captor();
        verify(messages).recordRetry(eq(restarted), wait.capture(), any(), any());
        assertThat(wait.getValue()).isBetween(Duration.ofSeconds(8), Duration.ofSeconds(12));
    }

    @Test
    void givesUpAtOnceAfterAPermanentFailure() {
        isReadable();
        failsWith(false);

        processor.process(FIRST);

        ArgumentCaptor<List<MessageIssue>> issues = ArgumentCaptor.captor();
        verify(messages).recordFailure(eq(FIRST), eq(false), eq("the reason"), issues.capture());
        assertThat(issues.getValue()).extracting(MessageIssue::code)
                .containsExactly(Code.UNKNOWN_CODE, Code.NOT_WRITTEN);
    }

    @Test
    void tellsTheOperatorWhatCouldNotBeWritten() {
        isReadable();
        failsWith(true);

        processor.process(FIRST);
        processor.process(LAST);

        ArgumentCaptor<List<MessageIssue>> issues = ArgumentCaptor.captor();
        verify(messages).recordRetry(any(), any(), any(), issues.capture());
        assertThat(issues.getValue().getLast().description()).isEqualTo(
                "The admission could not be written to the FHIR server yet. CareBridge will try again");
        verify(messages).recordFailure(any(), anyBoolean(), any(), issues.capture());
        assertThat(issues.getValue().getLast().description())
                .isEqualTo("The admission could not be written to the FHIR server");
    }

    /** These messages never got far enough to be read, so only the header can tell what they are. */
    @Test
    void namesAMessageThatWasNeverRead() {
        processor.process(new Claim(ID, LAST.attempt() + 1, 0, PAYLOAD));
        processor.process(new Claim(ID, LAST.attempt() + 1, 0, LAB_PAYLOAD));
        processor.process(new Claim(ID, LAST.attempt() + 1, 0, new byte[] {1}));

        ArgumentCaptor<List<MessageIssue>> issues = ArgumentCaptor.captor();
        verify(messages, times(3)).recordFailure(any(), anyBoolean(), any(), issues.capture());
        assertThat(issues.getAllValues()).extracting(all -> all.getFirst().description()).containsExactly(
                "The admission could not be written to the FHIR server",
                "The lab results could not be written to the FHIR server",
                "The message could not be written to the FHIR server");
    }

    @Test
    void givesUpAtOnceOnAnInvalidResource() {
        isReadable();
        InvalidResourceException problem = mock();
        when(problem.getMessage()).thenReturn("not valid at Encounter.class");
        when(writer.write(any())).thenThrow(problem);

        processor.process(FIRST);

        verify(messages).recordFailure(eq(FIRST), eq(false), eq("not valid at Encounter.class"), any());
    }

    @Test
    void givesUpOnAMistakeInCareBridgeWithoutQuotingIt() {
        when(parser.parse(any())).thenThrow(new IllegalStateException("Example^Ada"));

        processor.process(FIRST);

        verify(messages).recordFailure(
                eq(FIRST), eq(false), eq("Unexpected IllegalStateException in CareBridge"), any());
    }

    @Test
    void givesUpOnAMessageWhoseAttemptsNeverEnd() {
        processor.process(new Claim(ID, LAST.attempt() + 1, 0, PAYLOAD));

        verify(messages).recordFailure(any(), eq(false), eq("The last attempt was cut short"), any());
        verifyNoInteractions(parser, writer);
    }

    @Test
    void leavesTheMessageDueWhenTheDatabaseFails() {
        isReadable();
        when(writer.write(any())).thenReturn(List.of());
        var problem = new DataAccessResourceFailureException("no connection");
        when(messages.recordSuccess(any(), any())).thenThrow(problem);

        assertThatException().isThrownBy(() -> processor.process(FIRST)).isSameAs(problem);
        verify(messages, never()).recordFailure(any(), anyBoolean(), any(), any());
    }

    @Test
    void returnsTheResultOfTheAttemptThatReplacedThisOne() {
        isReadable();
        when(writer.write(any())).thenReturn(List.of());
        when(messages.recordSuccess(any(), any())).thenThrow(mock(ClaimLostException.class));
        InboundMessage current = message(MessageStatus.SUCCEEDED);
        when(messages.find(ID)).thenReturn(Optional.of(current));

        assertThat(processor.process(FIRST)).isSameAs(current);
    }

    @Test
    void writesLabResultsAndKeepsTheWarningsOfTheWriter() {
        parses(labResults("F"));
        isReadable();
        var noVisit = MessageIssue.warning(Code.UNKNOWN_VISIT, "PV1-19", "no such visit");
        when(labResultsWriter.write(any())).thenReturn(List.of(noVisit));

        processor.process(FIRST);

        verify(messages).recordReading(eq(FIRST), eq(MessageType.LAB_RESULTS), eq("hospital-a"), eq("MSG1"),
                eq("https://hospital-a.example/mrn|12345"),
                eq(List.of("order https://hospital-a.example/lab1/order|L1",
                        "order https://hospital-a.example/lab1/order|L2")), any());
        verify(messages).recordSuccess(FIRST, List.of(WARNING, noVisit));
        verifyNoInteractions(writer);
    }

    @Test
    void rejectsLabResultsThatCannotBeMapped() {
        parses(labResults("no such status"));
        when(messages.recordReading(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(message(MessageStatus.REJECTED));

        assertThat(processor.process(FIRST).status()).isEqualTo(MessageStatus.REJECTED);
        verifyNoInteractions(labResultsWriter);
    }

    /** Not rejected, because the message may be fine, and not retried, because later messages would wait for it. */
    @Test
    void failsAtOnceIfThePatientIsUnknownAndTellsTheOperatorWhatToDo() {
        parses(labResults("F"));
        isReadable();
        UnknownPatientException problem = mock();
        when(problem.getMessage()).thenReturn("no patient");
        when(labResultsWriter.write(any())).thenThrow(problem);

        processor.process(FIRST);

        ArgumentCaptor<List<MessageIssue>> issues = ArgumentCaptor.captor();
        verify(messages).recordFailure(eq(FIRST), eq(false), eq("no patient"), issues.capture());
        assertThat(issues.getValue()).extracting(MessageIssue::code)
                .containsExactly(Code.UNKNOWN_CODE, Code.UNKNOWN_PATIENT);
        assertThat(issues.getValue().getLast().description()).contains("retry this message once");
        verify(messages, never()).recordRetry(any(), any(), any(), any());
    }

    private void parses(MessageContent content) {
        when(parser.parse(PAYLOAD)).thenReturn(new ParsedMessage("hospital-a", "MSG1", content, List.of()));
    }

    /** Two orders with one result each. */
    private static LabResults labResults(String status) {
        String order = "OBR|1||%s^LAB1|24326-1^Electrolytes^LN|||202612190905|||||||||||||||||CH|F";
        String result = "OBX|1|ST|2951-2^Sodium^LN||normal||||||" + status;
        return LabMessages.readOrder(order.formatted("L1"), result, order.formatted("L2"), result);
    }

    private static Admission admission(String patientClass, FieldValue<String> admittedAt) {
        return new Admission(
                new AssignedIdentifier("https://a.example/mrn", "1"), new Absent<>(), new Absent<>(), new Absent<>(),
                new AssignedIdentifier("https://a.example/visit", "2"), patientClass, new Present<>("X"), admittedAt,
                ZoneId.of("America/New_York"));
    }

    private void failsWith(boolean temporary) {
        FhirServerException problem = mock();
        when(problem.isTemporary()).thenReturn(temporary);
        when(problem.getMessage()).thenReturn("the reason");
        when(writer.write(any())).thenThrow(problem);
    }

    private void isReadable() {
        when(messages.recordReading(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(message(MessageStatus.RECEIVED, WARNING));
    }

    private static InboundMessage message(MessageStatus status, MessageIssue... issues) {
        return new InboundMessage(ID, status, Instant.EPOCH, null, null, null, null, List.of(issues));
    }
}
