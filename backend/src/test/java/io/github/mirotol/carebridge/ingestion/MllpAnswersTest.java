package io.github.mirotol.carebridge.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessResourceFailureException;

import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageIssue.Code;
import io.github.mirotol.carebridge.messaging.MessageStatus;

@ExtendWith(OutputCaptureExtension.class)
class MllpAnswersTest {

    private static final byte[] MESSAGE =
            "MSH|^~\\&|ADT1|HOSP_A|CAREBRIDGE|CB|20261219083000||ADT^A01^ADT_A01|MSG00001|P|2.5.1\rPID|1||12345\r"
                    .getBytes(StandardCharsets.US_ASCII);

    private final MessageIntake intake = mock();
    private final MllpAnswers answers = new MllpAnswers(intake);

    @ParameterizedTest
    @CsvSource({
            "SUCCEEDED, AA", "RECEIVED, AA", "WAITING, AA", "RETRY_PENDING, AA", "REJECTED, AE", "FAILED, AE"})
    void answersAccordingToTheOutcome(MessageStatus outcome, String expected) {
        assertThat(answerTo(outcome)).contains("\rMSA|" + expected + "|MSG00001\r");
    }

    @ParameterizedTest
    @CsvSource({"MSH-9, AR", "MSH-11, AR", "MSH-12, AR", "MSH-15, AR", "MSH-18, AE", "MSH-14, AE", "OBX[1]-6, AE"})
    void refusesOnlyWhatTheHeaderRulesOut(String location, String expected) {
        assertThat(answerTo(MessageStatus.REJECTED, MessageIssue.error(Code.UNSUPPORTED, location, "Not supported")))
                .contains("\rMSA|" + expected + "|").contains("|Not supported\r");
    }

    @Test
    void refusesAMessageWithoutAProcessingId() {
        assertThat(answerTo(MessageStatus.REJECTED, MessageIssue.error(Code.MISSING_VALUE, "MSH-11", "Missing")))
                .contains("\rMSA|AR|MSG00001\rERR||MSH^1^11|101^Required field missing^HL70357|E|");
        // Without a control ID there is still a message that we could have accepted.
        assertThat(answerTo(MessageStatus.REJECTED, MessageIssue.error(Code.MISSING_VALUE, "MSH-10", "Missing")))
                .contains("\rMSA|AE|");
    }

    @Test
    void answersAReusedControlIdAsAnError() {
        assertThat(answerTo(MessageStatus.REJECTED, MessageIssue.error(Code.REUSED_CONTROL_ID, "MSH-10", "Used before")))
                .contains("\rMSA|AE|MSG00001\rERR||MSH^1^10|205^Duplicate key identifier^HL70357|E|");
    }

    @Test
    void mentionsWarningsButNotWhatWeAreStillWorkingOn() {
        String answer = answerTo(MessageStatus.RETRY_PENDING,
                MessageIssue.warning(Code.UNKNOWN_CODE, "PV1-4", "Left out"),
                MessageIssue.error(Code.NOT_WRITTEN, null, "CareBridge will try again"));

        assertThat(answer).contains("\rMSA|AA|", "|W|", "|Left out\r").doesNotContain("|E|", "try again");
    }

    @Test
    void asksForAMessageAgainThatCouldNotBeStored(CapturedOutput log) {
        when(intake.receive(any())).thenThrow(new DataAccessResourceFailureException("insert of PID|1||12345 failed"));

        assertThat(answer(new MllpReader.Frame(MESSAGE, false)))
                .contains("\rMSA|AR|MSG00001\rERR|||207^Application internal error^HL70357|E|")
                .contains("Send it again later").doesNotContain("12345");
        assertThat(log).contains("DataAccessResourceFailureException").doesNotContain("12345");
    }

    @Test
    void refusesALargerMessageWithoutStoringIt() {
        assertThat(answer(new MllpReader.Frame(MESSAGE, true)))
                .contains("\rMSA|AE|MSG00001\r").contains("larger than 262144 bytes");
        verifyNoInteractions(intake);
    }

    @Test
    void refusesAnEmptyMessageWithoutStoringIt() {
        assertThat(answer(new MllpReader.Frame(new byte[0], false))).contains("\rMSA|AE\r").contains("is empty");
        verifyNoInteractions(intake);
    }

    private String answerTo(MessageStatus outcome, MessageIssue... issues) {
        when(intake.receive(MESSAGE)).thenReturn(new InboundMessage(
                UUID.randomUUID(), outcome, Instant.EPOCH, null, "hospital-a", "MSG00001", null, List.of(issues)));
        return answer(new MllpReader.Frame(MESSAGE, false));
    }

    private String answer(MllpReader.Frame frame) {
        return new String(answers.answer(frame), StandardCharsets.US_ASCII);
    }
}
