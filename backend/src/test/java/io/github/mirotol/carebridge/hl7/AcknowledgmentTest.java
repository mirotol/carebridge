package io.github.mirotol.carebridge.hl7;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import ca.uhn.hl7v2.HL7Exception;
import ca.uhn.hl7v2.model.v251.message.ACK;
import ca.uhn.hl7v2.model.v251.segment.ERR;
import ca.uhn.hl7v2.parser.PipeParser;
import io.github.mirotol.carebridge.hl7.Acknowledgment.Code;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/** Most answers are read back with the HL7 library, which has no part in building them. */
class AcknowledgmentTest {

    private static final String MSH =
            "MSH|^~\\&|ADT1|HOSP_A^1.2.3^ISO|CAREBRIDGE|CB|20261219083000||ADT^A01^ADT_A01|MSG00001|P|2.5.1";
    private static final String MESSAGE = MSH + "\rPID|1||12345^^^HOSP_A^MR||Example^Ada^M^^^^L||19700517|F\r";
    private static final MessageIssue NO_RECORD_NUMBER = MessageIssue.error(
            MessageIssue.Code.MISSING_VALUE, "PID-3", "There is no medical record number (an identifier of type MR)");

    @Test
    void acceptsAMessage() {
        assertThat(answer(MESSAGE, Code.AA)).matches(
                "MSH\\|\\^~\\\\&\\|CAREBRIDGE\\|CB\\|ADT1\\|HOSP_A\\^1\\.2\\.3\\^ISO\\|\\d{14}\\+0000\\|"
                        + "\\|ACK\\^A01\\^ACK\\|[0-9A-Z]{1,20}\\|P\\|2\\.5\\.1\rMSA\\|AA\\|MSG00001\r");
    }

    @Test
    void canBeReadByTheLibrary() throws HL7Exception {
        ACK ack = parse(answer(MESSAGE, Code.AE, NO_RECORD_NUMBER));

        assertThat(ack.getMSH().getSendingApplication().getNamespaceID().getValue()).isEqualTo("CAREBRIDGE");
        assertThat(ack.getMSH().getReceivingApplication().getNamespaceID().getValue()).isEqualTo("ADT1");
        assertThat(ack.getMSH().getReceivingFacility().getUniversalID().getValue()).isEqualTo("1.2.3");
        assertThat(ack.getMSH().getMessageType().encode()).isEqualTo("ACK^A01^ACK");
        assertThat(ack.getMSH().getProcessingID().encode()).isEqualTo("P");
        assertThat(ack.getMSA().getAcknowledgmentCode().getValue()).isEqualTo("AE");
        assertThat(ack.getMSA().getMessageControlID().getValue()).isEqualTo("MSG00001");
        ERR error = ack.getERR();
        assertThat(error.getErrorLocation(0).encode()).isEqualTo("PID^1^3");
        assertThat(error.getHL7ErrorCode().encode()).isEqualTo("101^Required field missing^HL70357");
        assertThat(error.getSeverity().getValue()).isEqualTo("E");
        assertThat(error.getApplicationErrorCode().encode()).isEqualTo("MISSING_VALUE^^L");
        assertThat(error.getUserMessage().getValue()).isEqualTo(NO_RECORD_NUMBER.description());
    }

    @Test
    void hasItsOwnControlIdEveryTime() throws HL7Exception {
        String first = parse(answer(MESSAGE, Code.AA)).getMSH().getMessageControlID().getValue();
        String second = parse(answer(MESSAGE, Code.AA)).getMSH().getMessageControlID().getValue();

        assertThat(first).isNotEqualTo(second).isNotEqualTo("MSG00001");
    }

    @Test
    void escapesDelimitersInTheText() throws HL7Exception {
        var issue = MessageIssue.error(MessageIssue.Code.UNSUPPORTED, "MSH-9", "A|B^C~D\\E&F");

        String answer = answer(MESSAGE, Code.AR, issue);

        assertThat(answer).contains("|A\\F\\B\\S\\C\\R\\D\\E\\E\\T\\F\r");
        assertThat(parse(answer).getERR().getUserMessage().getValue()).isEqualTo("A|B^C~D\\E&F");
    }

    @Test
    void usesTheDelimitersOfTheSender() throws HL7Exception {
        String message = MESSAGE.replace('|', '#').replace('^', '*').replace('\\', '!');
        var issue = MessageIssue.error(MessageIssue.Code.UNSUPPORTED, "MSH-9", "Not #1, but ADT^A01*");

        String answer = answer(message, Code.AR, issue);

        assertThat(answer).startsWith("MSH#*~!&#CAREBRIDGE#CB#ADT1#HOSP_A*1.2.3*ISO#")
                .contains("\rMSA#AR#MSG00001\r").contains("#Not !F!1, but ADT^A01!S!\r");
        assertThat(parse(answer).getERR().getUserMessage().getValue()).isEqualTo(issue.description());
    }

    /** HL7 lets a sender leave out the last two delimiters. Nothing can be escaped then. */
    @Test
    void replacesDelimitersIfThereIsNoEscapeCharacter() {
        String answer = answer(MESSAGE.replace("^~\\&", "^~"), Code.AR,
                MessageIssue.error(MessageIssue.Code.UNSUPPORTED, "MSH-9", "Only ADT^A01 & ORU^R01"));

        assertThat(answer).startsWith("MSH|^~|CAREBRIDGE|").endsWith("|Only ADT A01 & ORU R01\r");
    }

    @Test
    void ignoresTheFifthDelimiterOfLaterVersions() {
        assertThat(answer(MESSAGE.replace("^~\\&", "^~\\&#"), Code.AR)).startsWith("MSH|^~\\&|CAREBRIDGE|");
    }

    /** The standard explains both fields in this way, and so does IHE. */
    @ParameterizedTest
    @MethodSource
    void saysWhichPartOfTheMessageTypeIsNotSupported(String type, String location, String condition)
            throws HL7Exception {
        ERR error = parse(answer(MESSAGE.replace("ADT^A01^ADT_A01", type), Code.AR,
                MessageIssue.error(MessageIssue.Code.UNSUPPORTED, "MSH-9", "Not supported"))).getERR();

        assertThat(error.getErrorLocation(0).encode()).isEqualTo(location);
        assertThat(error.getHL7ErrorCode().encode()).isEqualTo(condition);
    }

    static Stream<Arguments> saysWhichPartOfTheMessageTypeIsNotSupported() {
        return Stream.of(
                Arguments.of("ORM^O01^ORM_O01", "MSH^1^9^1^1", "200^Unsupported message type^HL70357"),
                Arguments.of("ADT^A02^ADT_A02", "MSH^1^9^1^2", "201^Unsupported event code^HL70357"),
                Arguments.of("ADT^A01^ADT_A05", "MSH^1^9^1^3", "200^Unsupported message type^HL70357"));
    }

    @Test
    void tellsAnUnsupportedProcessingIdFromAMissingOne() {
        assertThat(answer(MESSAGE.replace("|P|", "|T|"), Code.AR,
                MessageIssue.error(MessageIssue.Code.UNSUPPORTED, "MSH-11", "Only P")))
                .contains("|T|2.5.1\r", "\rERR||MSH^1^11|202^Unsupported processing id^HL70357|E|");
        assertThat(answer(MESSAGE.replace("|P|", "||"), Code.AR,
                MessageIssue.error(MessageIssue.Code.MISSING_VALUE, "MSH-11", "Missing")))
                .contains("||2.5.1\r", "\rERR||MSH^1^11|101^Required field missing^HL70357|E|");
    }

    @Test
    void namesTheSegmentThatAnIssueIsAbout() {
        assertThat(locationOf("OBX[12]-5")).isEqualTo("OBX^12^5");
        assertThat(locationOf("OBX[3]")).isEqualTo("OBX^3");
        assertThat(locationOf("PV1")).isEqualTo("PV1^1");
        assertThat(locationOf("PV1-19")).isEqualTo("PV1^1^19");
        assertThat(locationOf(null)).isEmpty();
    }

    /** ERR-2 has room for two digits only. */
    @Test
    void namesALocationInTheTextIfItDoesNotFitElsewhere() {
        String answer = answer(MESSAGE, Code.AE,
                MessageIssue.error(MessageIssue.Code.INVALID_VALUE, "OBX[100]-5", "Not a number"));

        assertThat(answer).contains("\rERR|||102^").endsWith("|OBX[100]-5: Not a number\r");
    }

    @ParameterizedTest
    @EnumSource(MessageIssue.Code.class)
    void hasAnErrorConditionForEveryCode(MessageIssue.Code code) {
        assertThat(answer(MESSAGE, Code.AE, MessageIssue.error(code, null, "Text")))
                .containsPattern("\rERR\\|\\|\\|(10[0-3]|20[0-7])\\^[A-Za-z ]+\\^HL70357\\|E\\|" + code + "\\^\\^L\\|");
    }

    @Test
    void tellsWarningsFromErrorsAndPutsErrorsFirst() {
        var warning = MessageIssue.warning(MessageIssue.Code.UNKNOWN_CODE, "PV1-4", "Left out");

        String[] segments = answer(MESSAGE, Code.AE, warning, NO_RECORD_NUMBER).split("\r");

        assertThat(segments[2]).startsWith("ERR||PID^1^3|").contains("|E|");
        assertThat(segments[3]).startsWith("ERR||PV1^1^4|").contains("|W|");
    }

    /** The message was used, so the sender has nothing to do. */
    @Test
    void reportsAPartThatWasOutdatedOnlyAsAWarning() {
        assertThat(answer(MESSAGE, Code.AA, MessageIssue.warning(MessageIssue.Code.SUPERSEDED, "PV1", "Not used")))
                .contains("\rMSA|AA|MSG00001\r")
                .endsWith("\rERR||PV1^1|207^Application internal error^HL70357|W|SUPERSEDED^^L|||Not used\r");
    }

    @Test
    void limitsTheNumberOfIssues() {
        byte[] answer = Acknowledgment.of(bytes(MESSAGE), Code.AE, Collections.nCopies(5000, NO_RECORD_NUMBER));

        assertThat(string(answer).split("\r")).hasSize(2 + Acknowledgment.MAX_ISSUES);
    }

    @Test
    void namesTheCharacterSetOfTheFieldsThatItRepeats() {
        String message = MESSAGE.replace("2.5.1", "2.5.1||||||UNICODE UTF-8").replace("ADT1", "KLINIK Ä\u0104");
        byte[] answer = Acknowledgment.of(message.getBytes(StandardCharsets.UTF_8), Code.AA, List.of());

        assertThat(new String(answer, StandardCharsets.UTF_8))
                .contains("|CB|KLINIK Ä\u0104|HOSP_A").contains("|P|2.5.1||||||UNICODE UTF-8\r");
    }

    @Test
    void answersAMessageWithoutAControlId() {
        assertThat(answer(MESSAGE.replace("MSG00001", ""), Code.AE)).contains("|ADT1|HOSP_A^").endsWith("\rMSA|AE\r");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "hello", "PID|1||12345", "MSH", "MSH|", "MSH||||||||||||", "MSH|||ADT1|HOSP_A|A|B|C||D|E",
            "MSHAAAAAAAAAAAA", "MSH|^^^^|ADT1|HOSP_A|A|B|20260101||ADT^A01|1|P|2.5.1", "\u0000\u00FF\u001C\r"})
    void answersAMessageWithoutAUsableHeader(String message) {
        assertThat(answer(message, Code.AE, MessageIssue.error(MessageIssue.Code.UNREADABLE, "MSH", "No header")))
                .matches("MSH\\|\\^~\\\\&\\|\\|\\|\\|\\|\\d{14}\\+0000\\|\\|ACK\\^\\^ACK\\|[0-9A-Z]{1,20}\\|\\|2\\.5\\.1\r"
                        + "MSA\\|AE\rERR\\|\\|MSH\\^1\\|100\\^Segment sequence error\\^HL70357\\|E\\|"
                        + "UNREADABLE\\^\\^L\\|\\|\\|No header\r");
    }

    /** These could end the answer too early, or make it very long. */
    @ParameterizedTest
    @ValueSource(strings = {"MSG\u001C", "MSG\u000B1", "MSG\u0000"})
    void doesNotRepeatControlCharacters(String controlId) {
        assertThat(answer(MESSAGE.replace("MSG00001", controlId), Code.AE)).endsWith("\rMSA|AE\r");
    }

    @Test
    void doesNotRepeatVeryLongFields() {
        assertThat(answer(MESSAGE.replace("MSG00001", "9".repeat(100_000)), Code.AE)).endsWith("\rMSA|AE\r")
                .hasSizeLessThan(500);
    }

    /** The whole message as one segment, because the sender used the wrong line ends. */
    @Test
    void repeatsNothingButTheHeaderFieldsItNeeds() {
        for (String lineEnd : List.of("\r", "\n", "")) {
            assertThat(answer(MESSAGE.replace("\r", lineEnd), Code.AE, NO_RECORD_NUMBER))
                    .doesNotContain("12345", "Example", "Ada", "19700517");
        }
    }

    private static String locationOf(String location) {
        String answer = answer(MESSAGE, Code.AE, MessageIssue.error(MessageIssue.Code.INVALID_VALUE, location, "Text"));
        return answer.split("\r")[2].split("\\|")[2];
    }

    private static ACK parse(String answer) throws HL7Exception {
        return (ACK) new PipeParser().parse(answer);
    }

    private static String answer(String message, Code code, MessageIssue... issues) {
        return string(Acknowledgment.of(bytes(message), code, List.of(issues)));
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static String string(byte[] bytes) {
        return new String(bytes, StandardCharsets.ISO_8859_1);
    }
}
