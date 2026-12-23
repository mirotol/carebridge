package io.github.mirotol.carebridge.hl7;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageIssue.Code;

class PatientMergeReaderTest {

    private static final String MSH = "MSH|^~\\&|ADT1|HOSP_A|CAREBRIDGE|CB|20261221110000||ADT^A40^ADT_A39|MSG00010|P|2.5.1";
    private static final String EVN = "EVN||20261221110000";
    private static final String PID = "PID|1||12345^^^HOSP_A^MR||Married^Ada^M^^^^L||19700517|F";
    private static final String MRG = "MRG|67890^^^HOSP_A^MR";
    private static final String MESSAGE = String.join("\r", MSH, EVN, PID, MRG) + "\r";
    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

    private final MessageParser parser = new MessageParser(new Hl7Properties("P", Map.of(
            "hospital-a", new Hl7Properties.Source("ADT1", "HOSP_A", NEW_YORK, null,
                    Map.of("HOSP_A", "https://a.example/mrn", "CLINIC", "https://clinic.example/mrn"),
                    Map.of("HOSP_A", "https://a.example/visit"), null, null, null))));

    @Test
    void readsBothNumbersAndTheBirthDate() {
        assertThat(merge(MESSAGE)).isEqualTo(new PatientMerge(
                new FieldValue.Present<>("20261221110000"),
                new AssignedIdentifier("https://a.example/mrn", "12345"),
                new AssignedIdentifier("https://a.example/mrn", "67890"),
                new FieldValue.Present<>("19700517"),
                NEW_YORK));
        assertThat(merge(MESSAGE.replace("19700517", "")).birthDate()).isEqualTo(new FieldValue.Absent<>());
        assertThat(merge(MESSAGE.replace("^ADT_A39", ""))).isNotNull();
    }

    /** Neither the kind of number nor its authority is taken from the place in the list. */
    @ParameterizedTest
    @ValueSource(strings = {
            "S1^^^USSSA^SS~67890^^^HOSP_A^MR",
            "67890^^^HOSP_A^MR~4^^^ELSEWHERE^MR",
            "67890^^^HOSP_A^MR~V1^^^HOSP_A^VN~5^^^HOSP_A",
            "67890^^^HOSP_A^MR~67890^^^HOSP_A^MR"})
    void findsTheRetiredNumberAmongOthers(String identifiers) {
        assertThat(merge(MESSAGE.replace("67890^^^HOSP_A^MR", identifiers)).retiredNumber().value()).isEqualTo("67890");
    }

    /** None of them changes what CareBridge stores. */
    @ParameterizedTest
    @ValueSource(strings = {
            "MRG|67890^^^HOSP_A^MR||ACCT1^^^HOSP_A^AN",
            "MRG|67890^^^HOSP_A^MR||||\"\"|ALT1^^^HOSP_A^VN|Example^Ada",
            "MRG|67890^^^HOSP_A^MR\rPV1|1|I|||||||||||||||||V9001^^^HOSP_A^VN",
            "MRG|67890^^^HOSP_A^MR\rZPI|1|something of the hospital's own"})
    void acceptsWhatItDoesNotNeed(String rest) {
        assertThat(merge(MESSAGE.replace(MRG, rest)).retiredNumber().value()).isEqualTo("67890");
    }

    static Stream<Arguments> problems() {
        String mrn = "67890^^^HOSP_A^MR";
        return Stream.of(
                Arguments.of("the structure of an admission", MESSAGE.replace("^ADT_A39", "^ADT_A01"), Code.UNSUPPORTED, "MSH-9"),
                Arguments.of("two merges", MESSAGE + PID + "\rMRG|11111^^^HOSP_A^MR\r", Code.UNSUPPORTED, "PID"),
                Arguments.of("two retired records", MESSAGE + "MRG|11111^^^HOSP_A^MR\r", Code.UNREADABLE, "MSH"),
                Arguments.of("a second merge after a segment that does not belong there", MESSAGE + "NK1|1\r" + PID + "\rMRG|11111^^^HOSP_A^MR\r", Code.UNREADABLE, "MSH"),
                Arguments.of("no patient", MESSAGE.replace(PID + "\r", ""), Code.UNREADABLE, "MSH"),
                Arguments.of("an empty patient segment", MESSAGE.replace(PID, "PID"), Code.MISSING_VALUE, "PID"),
                Arguments.of("no merge segment", MESSAGE.replace(MRG + "\r", ""), Code.MISSING_VALUE, "MRG"),
                Arguments.of("no surviving number", MESSAGE.replace("12345^^^HOSP_A^MR", ""), Code.MISSING_VALUE, "PID-3"),
                Arguments.of("no retired number", MESSAGE.replace(MRG, "MRG|||ACCT1^^^HOSP_A^AN"), Code.MISSING_VALUE, "MRG-1"),
                Arguments.of("a retired number of unstated type, as in the example of the standard", MESSAGE.replace(mrn, "67890^^^HOSP_A"), Code.MISSING_VALUE, "MRG-1"),
                Arguments.of("a retired visit number", MESSAGE.replace(mrn, "67890^^^HOSP_A^VN"), Code.MISSING_VALUE, "MRG-1"),
                Arguments.of("a retired number from a stranger", MESSAGE.replace(mrn, "67890^^^ELSEWHERE^MR"), Code.UNKNOWN_AUTHORITY, "MRG-1"),
                Arguments.of("two retired numbers", MESSAGE.replace(mrn, mrn + "~11111^^^HOSP_A^MR"), Code.AMBIGUOUS_PATIENT, "MRG-1"),
                Arguments.of("a number merged into itself", MESSAGE.replace("67890", "12345"), Code.INVALID_VALUE, "MRG-1"),
                Arguments.of("a visit that gets another number", MESSAGE.replace(MRG, MRG + "||||V9001^^^HOSP_A^VN"), Code.UNSUPPORTED, "MRG-5"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("problems")
    void rejects(String description, String message, Code code, String location) {
        ParsedMessage parsed = parse(message);

        assertThat(parsed.content()).isNull();
        assertThat(parsed.issues()).singleElement().satisfies(issue -> {
            assertThat(issue.code()).isEqualTo(code);
            assertThat(issue.location()).isEqualTo(location);
        });
    }

    /** The same number from two authorities is two people. */
    @Test
    void comparesTheAuthorityToo() {
        assertThat(merge(MESSAGE.replace("67890^^^HOSP_A", "12345^^^CLINIC")).retiredNumber())
                .isEqualTo(new AssignedIdentifier("https://clinic.example/mrn", "12345"));
    }

    @Test
    void reportsEveryProblemAtOnce() {
        assertThat(parse(MESSAGE.replace("12345^^^HOSP_A^MR", "").replace(MRG, "MRG|||||V9001")).issues())
                .extracting(MessageIssue::location).containsExactly("PID-3", "MRG-1", "MRG-5");
    }

    private PatientMerge merge(String message) {
        ParsedMessage parsed = parse(message);
        assertThat(parsed.issues()).isEmpty();
        return (PatientMerge) parsed.content();
    }

    private ParsedMessage parse(String message) {
        return parser.parse(message.getBytes(StandardCharsets.UTF_8));
    }
}
