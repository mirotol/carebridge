package io.github.mirotol.carebridge.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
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
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;

import io.github.mirotol.carebridge.fhir.AdmissionWriter;
import io.github.mirotol.carebridge.fhir.FhirServerException;
import io.github.mirotol.carebridge.fhir.InvalidResourceException;
import io.github.mirotol.carebridge.fhir.LabResultsWriter;
import io.github.mirotol.carebridge.fhir.PatientMergeWriter;
import io.github.mirotol.carebridge.fhir.UcumUnits;
import io.github.mirotol.carebridge.fhir.UnknownPatientException;
import io.github.mirotol.carebridge.fhir.UnknownVisitException;
import io.github.mirotol.carebridge.hl7.Admission;
import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.hl7.ContactDetails;
import io.github.mirotol.carebridge.hl7.FieldValue;
import io.github.mirotol.carebridge.hl7.FieldValue.Absent;
import io.github.mirotol.carebridge.hl7.FieldValue.Present;
import io.github.mirotol.carebridge.hl7.LabMessages;
import io.github.mirotol.carebridge.hl7.LabResults;
import io.github.mirotol.carebridge.hl7.MessageContent;
import io.github.mirotol.carebridge.hl7.MessageParser;
import io.github.mirotol.carebridge.hl7.ParsedMessage;
import io.github.mirotol.carebridge.hl7.PatientMerge;
import io.github.mirotol.carebridge.hl7.RaceAndEthnicity;
import io.github.mirotol.carebridge.mapping.AdmissionChanges;
import io.github.mirotol.carebridge.mapping.AdmissionPart;
import io.github.mirotol.carebridge.mapping.LabResultsChanges;
import io.github.mirotol.carebridge.mapping.PatientMergeChanges;
import io.github.mirotol.carebridge.messaging.Claim;
import io.github.mirotol.carebridge.messaging.ClaimLostException;
import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageIssue.Code;
import io.github.mirotol.carebridge.messaging.MessageStatus;
import io.github.mirotol.carebridge.messaging.MessageStore;
import io.github.mirotol.carebridge.messaging.MessageType;
import io.github.mirotol.carebridge.messaging.PatientWrites;
import io.github.mirotol.carebridge.messaging.Reading;
import io.github.mirotol.carebridge.messaging.TimeRange;

class MessageProcessorTest {

    private static final UUID ID = UUID.randomUUID();
    private static final byte[] PAYLOAD =
            "MSH|^~\\&|ADT1|HOSP_A|||||ADT^A01|MSG1|P|2.5.1\r".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] UPDATE_PAYLOAD =
            "MSH|^~\\&|ADT1|HOSP_A|||||ADT^A08|MSG1|P|2.5.1\r".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] DISCHARGE_PAYLOAD =
            "MSH|^~\\&|ADT1|HOSP_A|||||ADT^A03|MSG1|P|2.5.1\r".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] CANCELLED_DISCHARGE_PAYLOAD =
            "MSH|^~\\&|ADT1|HOSP_A|||||ADT^A13|MSG1|P|2.5.1\r".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] CANCELLED_ADMISSION_PAYLOAD =
            "MSH|^~\\&|ADT1|HOSP_A|||||ADT^A11|MSG1|P|2.5.1\r".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] MERGE_PAYLOAD =
            "MSH|^~\\&|ADT1|HOSP_A|||||ADT^A40|MSG1|P|2.5.1\r".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] LAB_PAYLOAD =
            "MSH|^~\\&|LAB1|HOSP_A|||||ORU^R01|MSG1|P|2.5.1\r".getBytes(StandardCharsets.US_ASCII);
    private static final Instant RECEIVED = Instant.parse("2026-12-19T13:30:00Z");
    private static final Claim FIRST = new Claim(ID, 1, 0, RECEIVED, PAYLOAD);
    private static final Claim LAST = new Claim(ID, 5, 0, RECEIVED, PAYLOAD);
    private static final RetryProperties RETRY = new RetryProperties(
            Duration.ofSeconds(1), Duration.ofMinutes(5), Duration.ofSeconds(10), Duration.ofMinutes(15),
            LAST.attempt());
    private static final MessageIssue WARNING = MessageIssue.warning(Code.UNKNOWN_CODE, "PV1-4", "unknown type");

    /** What an admission writes, as the store knows it. */
    private static final String PATIENT = "patient https://a.example/mrn|1";
    private static final String MRN_1 = "https://a.example/mrn|1";
    private static final String MRN_9 = "https://a.example/mrn|9";
    private static final String VISIT = "visit https://a.example/visit|2";
    private static final String END = "end https://a.example/visit|2";
    private static final String TAKES_PLACE = "takes-place https://a.example/visit|2";
    private static final String DISCHARGED = "discharge https://a.example/visit|2";
    private static final TimeRange RECORDED =
            new TimeRange(Instant.parse("2026-12-19T13:30:00Z"), Instant.parse("2026-12-19T13:31:00Z"));

    private final MessageStore messages = mock();
    private final MessageParser parser = mock();
    private final AdmissionWriter writer = mock();
    private final PatientMergeWriter mergeWriter = mock();
    private final LabResultsWriter labResultsWriter = mock();
    private final UcumUnits units = mock();
    private final MessageProcessor processor =
            new MessageProcessor(messages, parser, writer, mergeWriter, labResultsWriter, units, RETRY);

    @BeforeEach
    void parsesAnAdmissionWithOneWarning() {
        parses(admission("I", new Absent<>()));
    }

    @Test
    void rejectsWhatCannotBeMappedAndNamesEveryFaultyField() {
        parses(admission("no such class", new Present<>("20260230")));
        when(messages.recordReading(any(), any(), any(), any(), any(), any()))
                .thenReturn(read(MessageStatus.REJECTED));

        assertThat(processor.process(FIRST).status()).isEqualTo(MessageStatus.REJECTED);

        ArgumentCaptor<List<MessageIssue>> issues = ArgumentCaptor.captor();
        verify(messages).recordReading(eq(FIRST), eq(MessageType.ADMISSION), eq("hospital-a"), eq("MSG1"), any(),
                issues.capture());
        assertThat(issues.getValue()).filteredOn(MessageIssue::isError).extracting(MessageIssue::location)
                .containsExactly("PV1-2", "PV1-44");
        verify(messages, never()).recordFailure(any(), anyBoolean(), any(), any());
        verifyNoInteractions(writer);
    }

    @Test
    void writesNothingIfTheMessageIsFinishedAfterReading() {
        when(messages.recordReading(any(), any(), any(), any(), any(), any()))
                .thenReturn(read(MessageStatus.DUPLICATE));

        assertThat(processor.process(FIRST).status()).isEqualTo(MessageStatus.DUPLICATE);
        verifyNoInteractions(writer);
    }

    @Test
    void writesNothingWhileAnEarlierMessageForThePatientIsUnfinished() {
        when(messages.recordReading(
                eq(FIRST), eq(MessageType.ADMISSION), eq("hospital-a"), eq("MSG1"),
                eq(new PatientWrites("https://a.example/mrn|1", List.of(PATIENT, VISIT, TAKES_PLACE), RECORDED)), any()))
                .thenReturn(read(MessageStatus.WAITING));

        assertThat(processor.process(FIRST).status()).isEqualTo(MessageStatus.WAITING);
        verifyNoInteractions(writer);
    }

    @Test
    void writesAMessageThatIsWaitingForARetry() {
        when(messages.recordReading(any(), any(), any(), any(), any(), any()))
                .thenReturn(read(MessageStatus.RETRY_PENDING));
        when(writer.write(any(), any())).thenReturn(List.of());

        processor.process(new Claim(ID, 2, 0, RECEIVED, PAYLOAD));

        verify(messages).recordSuccess(new Claim(ID, 2, 0, RECEIVED, PAYLOAD), List.of());
    }

    /** Only the attempt that a supervisor approved skips the birth-date check, and only for an update. */
    @Test
    void skipsTheBirthDateCheckOnlyForAnApprovedUpdate() {
        isReadable();
        parses(patientUpdate());
        when(writer.writeWithApprovedBirthDate(any(), any())).thenReturn(List.of());

        processor.process(new Claim(ID, 2, 1, RECEIVED, PAYLOAD, true));
        verify(writer).writeWithApprovedBirthDate(any(), any());

        clearInvocations(writer);
        parses(admission("I", new Absent<>()));
        when(writer.write(any(), any())).thenReturn(List.of());
        processor.process(new Claim(ID, 3, 2, RECEIVED, PAYLOAD, true));
        verify(writer).write(any(), any());
        verify(writer, never()).writeWithApprovedBirthDate(any(), any());
    }

    @Test
    void keepsWarningsWhenItSucceeds() {
        isReadable();
        when(writer.write(any(), any())).thenReturn(List.of());

        processor.process(FIRST);

        verify(messages).recordSuccess(FIRST, List.of(WARNING));
    }

    @Test
    void rejectsWhatTheWriterDoubts() {
        isReadable();
        var doubt = MessageIssue.error(Code.AMBIGUOUS_PATIENT, "PID-7", "another birth date");
        when(writer.write(any(), any())).thenReturn(List.of(doubt));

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
        var restarted = new Claim(ID, LAST.attempt() + 1, LAST.attempt(), RECEIVED, PAYLOAD);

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
        processor.process(new Claim(ID, LAST.attempt() + 1, 0, RECEIVED, PAYLOAD));
        processor.process(new Claim(ID, LAST.attempt() + 1, 0, RECEIVED, UPDATE_PAYLOAD));
        processor.process(new Claim(ID, LAST.attempt() + 1, 0, RECEIVED, DISCHARGE_PAYLOAD));
        processor.process(new Claim(ID, LAST.attempt() + 1, 0, RECEIVED, CANCELLED_DISCHARGE_PAYLOAD));
        processor.process(new Claim(ID, LAST.attempt() + 1, 0, RECEIVED, CANCELLED_ADMISSION_PAYLOAD));
        processor.process(new Claim(ID, LAST.attempt() + 1, 0, RECEIVED, MERGE_PAYLOAD));
        processor.process(new Claim(ID, LAST.attempt() + 1, 0, RECEIVED, LAB_PAYLOAD));
        processor.process(new Claim(ID, LAST.attempt() + 1, 0, RECEIVED, new byte[] {1}));

        ArgumentCaptor<List<MessageIssue>> issues = ArgumentCaptor.captor();
        verify(messages, times(8)).recordFailure(any(), anyBoolean(), any(), issues.capture());
        assertThat(issues.getAllValues()).extracting(all -> all.getFirst().description()).containsExactly(
                "The admission could not be written to the FHIR server",
                "The patient update could not be written to the FHIR server",
                "The discharge could not be written to the FHIR server",
                "The cancelled discharge could not be written to the FHIR server",
                "The cancelled admission could not be written to the FHIR server",
                "The merge could not be written to the FHIR server",
                "The lab results could not be written to the FHIR server",
                "The message could not be written to the FHIR server");
    }

    @Test
    void givesUpAtOnceOnAnInvalidResource() {
        isReadable();
        InvalidResourceException problem = mock();
        when(problem.getMessage()).thenReturn("not valid at Encounter.class");
        when(writer.write(any(), any())).thenThrow(problem);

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
        processor.process(new Claim(ID, LAST.attempt() + 1, 0, RECEIVED, PAYLOAD));

        verify(messages).recordFailure(any(), eq(false), eq("The last attempt was cut short"), any());
        verifyNoInteractions(parser, writer);
    }

    @Test
    void leavesTheMessageDueWhenTheDatabaseFails() {
        isReadable();
        when(writer.write(any(), any())).thenReturn(List.of());
        var problem = new DataAccessResourceFailureException("no connection");
        when(messages.recordSuccess(any(), any())).thenThrow(problem);

        assertThatException().isThrownBy(() -> processor.process(FIRST)).isSameAs(problem);
        verify(messages, never()).recordFailure(any(), anyBoolean(), any(), any());
    }

    @Test
    void returnsTheResultOfTheAttemptThatReplacedThisOne() {
        isReadable();
        when(writer.write(any(), any())).thenReturn(List.of());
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
                eq(new PatientWrites("https://hospital-a.example/mrn|12345", List.of(
                        "order https://hospital-a.example/lab1/order|L1",
                        "order https://hospital-a.example/lab1/order|L2"), null)), any());
        verify(messages).recordSuccess(FIRST, List.of(WARNING, noVisit));
        verifyNoInteractions(writer);
    }

    @Test
    void rejectsLabResultsThatCannotBeMapped() {
        parses(labResults("no such status"));
        when(messages.recordReading(any(), any(), any(), any(), any(), any()))
                .thenReturn(read(MessageStatus.REJECTED));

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

    @Test
    void writesEveryPartOfAnAdmissionIfNothingNewerHas() {
        assertThat(partsWrittenAfter())
                .containsExactly(AdmissionPart.PATIENT, AdmissionPart.VISIT, AdmissionPart.TAKES_PLACE);

        verify(messages).recordSuccess(FIRST, List.of(WARNING));
    }

    @Test
    void leavesOutThePartsThatANewerMessageHasWritten() {
        assertThat(partsWrittenAfter(PATIENT)).containsExactly(AdmissionPart.VISIT, AdmissionPart.TAKES_PLACE);
        assertWarningsAbout("PID");

        assertThat(partsWrittenAfter(VISIT)).containsExactly(AdmissionPart.PATIENT, AdmissionPart.TAKES_PLACE);
        assertWarningsAbout("PV1");

        assertThat(partsWrittenAfter(VISIT, TAKES_PLACE)).containsExactly(AdmissionPart.PATIENT);
        assertWarningsAbout("PV1");
    }

    @Test
    void leavesOutAnEndThatANewerMessageHasWritten() {
        parses(admission(MessageType.DISCHARGE, "I", new Absent<>(), new Present<>("202612191640")));

        assertThat(partsWrittenAfter(PATIENT, VISIT))
                .containsExactly(AdmissionPart.END, AdmissionPart.DISCHARGE);
        assertWarningsAbout("PID", "PV1");

        assertThat(partsWrittenAfter(END))
                .containsExactly(AdmissionPart.PATIENT, AdmissionPart.VISIT, AdmissionPart.DISCHARGE);
        assertWarningsAbout("PV1-45");
    }

    /** A cancelled visit has no end, so what a newer update said about it is no loss, unless it is not cancelled. */
    @Test
    void saysIfANewerMessageKeepsAnAdmissionFromBeingCancelled() {
        parses(admission(MessageType.ADMISSION_CANCELLED, "I", new Absent<>()));

        assertThat(partsWrittenAfter(VISIT, END)).containsExactly(
                AdmissionPart.PATIENT, AdmissionPart.TAKES_PLACE, AdmissionPart.DISCHARGE);
        assertWarningsAbout("PV1");

        assertThat(partsWrittenAfter(VISIT, TAKES_PLACE)).containsExactly(
                AdmissionPart.PATIENT, AdmissionPart.END, AdmissionPart.DISCHARGE);
        assertWarningsAbout("PV1", "EVN");

        assertThat(partsWrittenAfter(PATIENT, VISIT, END, TAKES_PLACE, DISCHARGED)).isEmpty();
        assertWarningsAbout("PID", "PV1", "PV1-45", "EVN");
    }

    /** A message must not overtake another in something that it does not mention. */
    @ParameterizedTest
    @EnumSource(value = MessageType.class, mode = EnumSource.Mode.EXCLUDE, names = {"PATIENT_MERGE", "LAB_RESULTS"})
    void comparesOnlyWhatTheMessageSaysSomethingAbout(MessageType type) {
        List<FieldValue<String>> ends = List.of(
                new Absent<>(), new FieldValue.Deleted<>(), new Present<>("202612191640"));
        for (FieldValue<String> end : ends) {
            clearInvocations(messages);
            parses(admission(type, "I", new Absent<>(), end));
            when(messages.recordReading(any(), any(), any(), any(), any(), any()))
                    .thenReturn(read(MessageStatus.WAITING));

            processor.process(FIRST);

            boolean isEmpty = end instanceof Absent;
            List<String> keys = switch (type) {
                case ADMISSION -> isEmpty
                        ? List.of(PATIENT, VISIT, TAKES_PLACE)
                        : List.of(PATIENT, VISIT, END, TAKES_PLACE);
                case PATIENT_UPDATE -> isEmpty ? List.of(PATIENT, VISIT) : List.of(PATIENT, VISIT, END);
                case DISCHARGE -> List.of(PATIENT, VISIT, END, DISCHARGED);
                case DISCHARGE_CANCELLED -> List.of(PATIENT, VISIT, END);
                case ADMISSION_CANCELLED -> List.of(PATIENT, VISIT, END, TAKES_PLACE, DISCHARGED);
                case PATIENT_MERGE, LAB_RESULTS -> throw new IllegalArgumentException();
            };
            verify(messages).recordReading(eq(FIRST), eq(type), eq("hospital-a"), eq("MSG1"),
                    eq(new PatientWrites("https://a.example/mrn|1", keys, RECORDED)), any());
        }
    }

    /** Nobody has to do anything, so it is not a failure. The writer still looks for contradictions. */
    @Test
    void succeedsIfNothingIsLeftToWrite() {
        assertThat(partsWrittenAfter(PATIENT, VISIT, TAKES_PLACE)).isEmpty();
        assertWarningsAbout("PID", "PV1");
    }

    /** An update about the patient only. It must not stand in the way of any visit. */
    @Test
    void comparesOnlyThePatientIfThereIsNoVisit() {
        parses(patientUpdate());

        partsWrittenAfter(PATIENT);

        assertWarningsAbout("PID");
        verify(messages).recordReading(eq(FIRST), eq(MessageType.PATIENT_UPDATE), eq("hospital-a"), eq("MSG1"),
                eq(new PatientWrites("https://a.example/mrn|1", List.of(PATIENT), RECORDED)), any());
    }

    @ParameterizedTest
    @EnumSource(value = MessageType.class, mode = EnumSource.Mode.EXCLUDE, names = {"PATIENT_MERGE", "LAB_RESULTS"})
    void tellsTheOperatorIfAPatientHasDisappeared(MessageType type) {
        parses(admission(type, "I", new Absent<>()));
        isReadable();
        UnknownPatientException problem = mock();
        when(problem.getMessage()).thenReturn("no patient");
        when(writer.write(any(), any())).thenThrow(problem);

        processor.process(FIRST);

        ArgumentCaptor<List<MessageIssue>> issues = ArgumentCaptor.captor();
        verify(messages).recordFailure(eq(FIRST), eq(false), eq("no patient"), issues.capture());
        assertThat(issues.getValue().getLast().code()).isEqualTo(Code.UNKNOWN_PATIENT);
        assertThat(issues.getValue().getLast().description()).contains("no longer has them");
    }

    @Test
    void tellsTheOperatorIfAVisitHasDisappeared() {
        isReadable();
        UnknownVisitException problem = mock();
        when(problem.getMessage()).thenReturn("no visit");
        when(writer.write(any(), any())).thenThrow(problem);

        processor.process(FIRST);

        ArgumentCaptor<List<MessageIssue>> issues = ArgumentCaptor.captor();
        verify(messages).recordFailure(eq(FIRST), eq(false), eq("no visit"), issues.capture());
        assertThat(issues.getValue().getLast().code()).isEqualTo(Code.UNKNOWN_VISIT);
        assertThat(issues.getValue().getLast().description()).contains("no longer has it");
    }

    @Test
    void mergesTwoPatients() {
        parses(merge());
        isReadable();
        var nothing = MessageIssue.warning(Code.UNKNOWN_PATIENT, "MRG-1", "nobody has it");
        when(mergeWriter.write(any())).thenReturn(List.of(nothing));

        processor.process(FIRST);

        verify(messages).recordReading(eq(FIRST), eq(MessageType.PATIENT_MERGE), eq("hospital-a"), eq("MSG1"),
                eq(new PatientWrites(MRN_1, List.of("merge " + MRN_9), RECORDED, MRN_9)), any());
        verify(mergeWriter).write(new PatientMergeChanges(
                new AssignedIdentifier("https://a.example/mrn", "1"),
                new AssignedIdentifier("https://a.example/mrn", "9"), new Present<>("1970-05-17")));
        verify(messages).recordSuccess(FIRST, List.of(WARNING, nothing));
    }

    /** What the store remembers counts, also if the FHIR server never had the retired patient. */
    @Test
    void rejectsAMergeWithANumberThatIsRetired() {
        parses(merge());
        readsWithSurvivor("https://a.example/mrn|3");
        processor.process(FIRST);
        verify(messages).recordRejection(FIRST, List.of(WARNING, PatientMergeWriter.SURVIVOR_RETIRED));

        clearInvocations(messages);
        isReadable();
        when(messages.findSurvivingKey(MRN_9)).thenReturn(Optional.of("https://a.example/mrn|3"));
        processor.process(FIRST);
        verify(messages).recordRejection(FIRST, List.of(WARNING, PatientMergeWriter.MERGED_INTO_ANOTHER));
        verifyNoInteractions(mergeWriter);

        // This one is done already. The FHIR server knows best whether there is anything left to do.
        when(messages.findSurvivingKey(MRN_9)).thenReturn(Optional.of(MRN_1));
        processor.process(FIRST);
        verify(messages).recordSuccess(FIRST, List.of(WARNING));
    }

    @Test
    void tellsTheOperatorToWaitForTheAdmissionOfTheSurvivor() {
        parses(merge());
        isReadable();
        UnknownPatientException problem = mock();
        when(mergeWriter.write(any())).thenThrow(problem);

        processor.process(FIRST);

        assertFailedWith("that should stay");
    }

    /** Also if a supervisor has approved the attempt a moment before the merge was recorded. */
    @Test
    void neverWritesThePatientOfARetiredNumber() {
        for (boolean approved : List.of(false, true)) {
            clearInvocations(messages, writer);
            parses(admission(MessageType.PATIENT_UPDATE, "I", new Absent<>()));
            // A newer message about the retired record makes no difference, and needs no second warning.
            when(messages.recordReading(any(), any(), any(), any(), any(), any())).thenReturn(new Reading(
                    message(MessageStatus.RECEIVED), Set.of(PATIENT), "https://a.example/mrn|3"));
            var claim = new Claim(ID, 2, 1, RECEIVED, PAYLOAD, approved);

            processor.process(claim);

            ArgumentCaptor<AdmissionChanges> changes = ArgumentCaptor.captor();
            verify(writer).write(changes.capture(), eq(Set.of(AdmissionPart.VISIT)));
            assertThat(changes.getValue().medicalRecordNumber().value()).isEqualTo("3");
            verify(writer, never()).writeWithApprovedBirthDate(any(), any());
            assertRetiredNumberIsTheOnlyWarning(claim);
        }
    }

    @Test
    void writesLabResultsForTheSurvivor() {
        parses(labResults("F"));
        when(messages.recordReading(any(), any(), any(), any(), any(), any())).thenReturn(new Reading(
                message(MessageStatus.RECEIVED), Set.of(), "https://a.example/mrn|3"));

        processor.process(FIRST);

        ArgumentCaptor<LabResultsChanges> changes = ArgumentCaptor.captor();
        verify(labResultsWriter).write(changes.capture());
        assertThat(changes.getValue().medicalRecordNumber().value()).isEqualTo("3");
        assertRetiredNumberIsTheOnlyWarning(FIRST);
    }

    @Test
    void neverCreatesASurvivorFromAMessageWithTheRetiredNumber() {
        readsWithSurvivor("https://a.example/mrn|3");
        UnknownPatientException problem = mock();
        when(writer.write(any(), any())).thenThrow(problem);

        processor.process(FIRST);

        assertFailedWith("A merge has replaced");
    }

    private void readsWithSurvivor(String survivingKey) {
        when(messages.recordReading(any(), any(), any(), any(), any(), any())).thenReturn(
                new Reading(message(MessageStatus.RECEIVED, WARNING), Set.of(), survivingKey));
    }

    private void assertRetiredNumberIsTheOnlyWarning(Claim claim) {
        ArgumentCaptor<List<MessageIssue>> issues = ArgumentCaptor.captor();
        verify(messages).recordSuccess(eq(claim), issues.capture());
        assertThat(issues.getValue()).singleElement().satisfies(issue -> {
            assertThat(issue.isError()).isFalse();
            assertThat(issue.code()).isEqualTo(Code.RETIRED_NUMBER);
            assertThat(issue.location()).isEqualTo("PID-3");
        });
    }

    private void assertFailedWith(String text) {
        ArgumentCaptor<List<MessageIssue>> issues = ArgumentCaptor.captor();
        verify(messages).recordFailure(eq(FIRST), eq(false), any(), issues.capture());
        assertThat(issues.getValue().getLast().code()).isEqualTo(Code.UNKNOWN_PATIENT);
        assertThat(issues.getValue().getLast().description()).contains(text);
    }

    private Set<AdmissionPart> partsWrittenAfter(String... overtaken) {
        clearInvocations(messages, writer);
        when(messages.recordReading(any(), any(), any(), any(), any(), any()))
                .thenReturn(new Reading(message(MessageStatus.RECEIVED, WARNING), Set.of(overtaken)));
        when(writer.write(any(), any())).thenReturn(List.of());

        processor.process(FIRST);

        ArgumentCaptor<Set<AdmissionPart>> parts = ArgumentCaptor.captor();
        verify(writer).write(any(), parts.capture());
        return parts.getValue();
    }

    private void assertWarningsAbout(String... segments) {
        ArgumentCaptor<List<MessageIssue>> issues = ArgumentCaptor.captor();
        verify(messages).recordSuccess(eq(FIRST), issues.capture());
        assertThat(issues.getValue()).noneMatch(MessageIssue::isError);
        assertThat(issues.getValue()).filteredOn(issue -> issue.code() == Code.SUPERSEDED)
                .extracting(MessageIssue::location).containsExactly(segments);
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

    private static PatientMerge merge() {
        return new PatientMerge(new Present<>("202612190830"), new AssignedIdentifier("https://a.example/mrn", "1"),
                new AssignedIdentifier("https://a.example/mrn", "9"), new Present<>("19700517"),
                ZoneId.of("America/New_York"));
    }

    private static Admission patientUpdate() {
        return new Admission(
                MessageType.PATIENT_UPDATE,
                new Present<>("202612190830"),
                new AssignedIdentifier("https://a.example/mrn", "1"), new Absent<>(), new Absent<>(), new Absent<>(),
                ContactDetails.NOT_MENTIONED, RaceAndEthnicity.NOT_MENTIONED,
                null, null, new Absent<>(), new Absent<>(), new Absent<>(), new Absent<>(), ZoneId.of("America/New_York"));
    }

    private static Admission admission(String patientClass, FieldValue<String> admittedAt) {
        return admission(MessageType.ADMISSION, patientClass, admittedAt);
    }

    private static Admission admission(MessageType type, String patientClass, FieldValue<String> admittedAt) {
        return admission(type, patientClass, admittedAt, new Absent<>());
    }

    private static Admission admission(
            MessageType type, String patientClass, FieldValue<String> admittedAt, FieldValue<String> dischargedAt) {
        return new Admission(
                type,
                new Present<>("202612190830"),
                new AssignedIdentifier("https://a.example/mrn", "1"), new Absent<>(), new Absent<>(), new Absent<>(),
                ContactDetails.NOT_MENTIONED, RaceAndEthnicity.NOT_MENTIONED,
                new AssignedIdentifier("https://a.example/visit", "2"), patientClass, new Present<>("X"), admittedAt,
                dischargedAt, new Absent<>(), ZoneId.of("America/New_York"));
    }

    private void failsWith(boolean temporary) {
        FhirServerException problem = mock();
        when(problem.isTemporary()).thenReturn(temporary);
        when(problem.getMessage()).thenReturn("the reason");
        when(writer.write(any(), any())).thenThrow(problem);
    }

    private void isReadable() {
        when(messages.recordReading(any(), any(), any(), any(), any(), any()))
                .thenReturn(read(MessageStatus.RECEIVED, WARNING));
    }

    private static Reading read(MessageStatus status, MessageIssue... issues) {
        return new Reading(message(status, issues), Set.of());
    }

    private static InboundMessage message(MessageStatus status, MessageIssue... issues) {
        return new InboundMessage(ID, status, Instant.EPOCH, null, null, null, null, List.of(issues));
    }
}
