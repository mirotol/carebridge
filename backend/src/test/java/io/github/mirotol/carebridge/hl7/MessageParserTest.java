package io.github.mirotol.carebridge.hl7;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.ZoneId;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageIssue.Code;
import io.github.mirotol.carebridge.messaging.MessageType;

class MessageParserTest {

    private static final String MSH = "MSH|^~\\&|ADT1|HOSP_A|CAREBRIDGE|CB|20261219083000||ADT^A01^ADT_A01|MSG00001|P|2.5.1";
    private static final String EVN = "EVN||20261219083000";
    private static final String PID = "PID|1||12345^^^HOSP_A^MR||Example^Ada^M^^^^L||19700517|F";
    private static final String PV1 = "PV1|1|I|ICU^101^A||||||||||||||||V9001^^^HOSP_A^VN";
    private static final String MESSAGE = String.join("\r", MSH, EVN, PID, PV1) + "\r";

    private static final String UPDATE = MESSAGE.replace("ADT^A01^ADT_A01", "ADT^A08^ADT_A01");
    private static final String DISCHARGE = MESSAGE.replace("ADT^A01^ADT_A01", "ADT^A03^ADT_A03");
    private static final String CANCELLED_DISCHARGE = MESSAGE.replace("ADT^A01^ADT_A01", "ADT^A13^ADT_A01");
    private static final String CANCELLED_ADMISSION = MESSAGE.replace("ADT^A01^ADT_A01", "ADT^A11^ADT_A09");
    /** Follows {@link #PV1}: the admission and the discharge time. */
    private static final String TIMES = "|".repeat(25) + "202612190815|202612191640";

    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

    private final MessageParser parser = parserFor("P");

    private static MessageParser parserFor(String processingId) {
        return new MessageParser(new Hl7Properties(processingId, Map.of(
                "hospital-a", new Hl7Properties.Source("ADT1", "HOSP_A", NEW_YORK, null,
                        Map.of("HOSP_A", "https://a.example/mrn", "CLINIC", "https://clinic.example/mrn"),
                        Map.of("HOSP_A", "https://a.example/visit"), null, null, null))));
    }

    @Test
    void readsAnAdmission() {
        ParsedMessage parsed = parse(MESSAGE);

        assertThat(parsed.issues()).isEmpty();
        assertThat(parsed.source()).isEqualTo("hospital-a");
        assertThat(parsed.controlId()).isEqualTo("MSG00001");
        assertThat(parsed.content()).isEqualTo(new Admission(
                MessageType.ADMISSION,
                new FieldValue.Present<>("20261219083000"),
                new AssignedIdentifier("https://a.example/mrn", "12345"),
                new FieldValue.Present<>(new PersonName("Example", "Ada", "M", null, null)),
                new FieldValue.Present<>("19700517"),
                new FieldValue.Present<>("F"),
                ContactDetails.NOT_MENTIONED, RaceAndEthnicity.NOT_MENTIONED,
                new AssignedIdentifier("https://a.example/visit", "V9001"),
                "I",
                new FieldValue.Absent<>(),
                new FieldValue.Absent<>(),
                new FieldValue.Absent<>(),
                new FieldValue.Absent<>(),
                NEW_YORK));
    }

    @Test
    void readsWhenAVisitStartedAndEnded() {
        for (String message : new String[] {MESSAGE, UPDATE, DISCHARGE, CANCELLED_DISCHARGE, CANCELLED_ADMISSION}) {
            Admission ended = admission(message.replace(PV1, PV1 + TIMES));
            assertThat(ended.admittedAt()).isEqualTo(new FieldValue.Present<>("202612190815"));
            assertThat(ended.dischargedAt()).isEqualTo(new FieldValue.Present<>("202612191640"));
            assertThat(ended.visitNumber().value()).isEqualTo("V9001");

            assertThat(admission(message).dischargedAt()).isEqualTo(new FieldValue.Absent<>());
            assertThat(admission(message.replace(PV1, PV1 + TIMES.replace("202612191640", "\"\""))).dischargedAt())
                    .isEqualTo(new FieldValue.Deleted<>());
        }
    }

    /** HL7 v2.5.1 allows it, but does not say what it means. */
    @Test
    void doesNotChooseBetweenTwoDischargeTimes() {
        assertThat(parse(DISCHARGE.replace(PV1, PV1 + TIMES + "~202612201000")).issues()).singleElement()
                .satisfies(issue -> {
                    assertThat(issue.code()).isEqualTo(Code.UNSUPPORTED);
                    assertThat(issue.location()).isEqualTo("PV1-45");
                });
        assertThat(admission(DISCHARGE.replace(PV1, PV1 + TIMES + "~~202612191640")).dischargedAt())
                .isEqualTo(new FieldValue.Present<>("202612191640"));
    }

    @Test
    void tellsTheEventsApart() {
        assertThat(admission(MESSAGE).type()).isEqualTo(MessageType.ADMISSION);
        assertThat(admission(UPDATE).type()).isEqualTo(MessageType.PATIENT_UPDATE);
        assertThat(admission(DISCHARGE).type()).isEqualTo(MessageType.DISCHARGE);
        assertThat(admission(CANCELLED_DISCHARGE).type()).isEqualTo(MessageType.DISCHARGE_CANCELLED);
        assertThat(admission(CANCELLED_ADMISSION).type()).isEqualTo(MessageType.ADMISSION_CANCELLED);
        assertThat(admission(UPDATE.replace("^ADT_A01", "")).type()).isEqualTo(MessageType.PATIENT_UPDATE);
        assertThat(admission(DISCHARGE.replace("^ADT_A03", "")).type()).isEqualTo(MessageType.DISCHARGE);
        assertThat(admission(CANCELLED_ADMISSION.replace("^ADT_A09", "")).type())
                .isEqualTo(MessageType.ADMISSION_CANCELLED);
    }

    static Stream<Arguments> updatesAboutThePatientOnly() {
        return Stream.of(
                Arguments.of("no visit number", UPDATE.replace("V9001^^^HOSP_A^VN", "")),
                Arguments.of("a deleted visit number", UPDATE.replace("V9001", "\"\"")),
                Arguments.of("the class that means not applicable", UPDATE.replace(PV1, "PV1|1|N")),
                Arguments.of("no patient class", UPDATE.replace(PV1, "PV1|1")),
                Arguments.of("no visit segment", UPDATE.replace(PV1 + "\r", "")));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("updatesAboutThePatientOnly")
    void acceptsAnUpdateWithoutAVisit(String description, String message) {
        Admission update = admission(message);

        assertThat(update.visitNumber()).isNull();
        assertThat(update.patientClass()).isNull();
        assertThat(update.medicalRecordNumber().value()).isEqualTo("12345");
    }

    @Test
    void tellsDeletedFieldsFromAbsentOnes() {
        Admission deleted = admission(MESSAGE.replace("Example^Ada^M^^^^L||19700517|F", "\"\"||\"\"|\"\""));
        Admission absent = admission(MESSAGE.replace("Example^Ada^M^^^^L||19700517|F", "||||"));

        assertThat(deleted.name()).isEqualTo(new FieldValue.Deleted<>());
        assertThat(deleted.birthDate()).isEqualTo(new FieldValue.Deleted<>());
        assertThat(deleted.administrativeSex()).isEqualTo(new FieldValue.Deleted<>());
        assertThat(absent.name()).isEqualTo(new FieldValue.Absent<>());
        assertThat(absent.birthDate()).isEqualTo(new FieldValue.Absent<>());
        assertThat(absent.administrativeSex()).isEqualTo(new FieldValue.Absent<>());
    }

    @Test
    void readsWhenTheEventWasRecorded() {
        assertThat(admission(MESSAGE.replace(EVN, "EVN||202612190830-0500^M|||||")).recordedAt())
                .isEqualTo(new FieldValue.Present<>("202612190830-0500"));
        assertThat(admission(MESSAGE.replace(EVN, "EVN|A01")).recordedAt()).isEqualTo(new FieldValue.Absent<>());
        assertThat(admission(MESSAGE.replace(EVN + "\r", "")).recordedAt()).isEqualTo(new FieldValue.Absent<>());
    }

    @Test
    void prefersTheLegalName() {
        Admission admission = admission(MESSAGE.replace("Example^Ada^M^^^^L", "Before^Ada^^^^^M~Example^Ada^^^^^L"));

        assertThat(admission.name())
                .isEqualTo(new FieldValue.Present<>(new PersonName("Example", "Ada", null, null, null)));
    }

    static Stream<Arguments> acceptableVariations() {
        return Stream.of(
                Arguments.of("no EVN segment", MESSAGE.replace(EVN + "\r", "")),
                Arguments.of("no structure in MSH-9", MESSAGE.replace("^ADT_A01", "")),
                Arguments.of("an extra local segment", MESSAGE + "ZPI|1|local\r"),
                Arguments.of("a recorded time that is not one", MESSAGE.replace("EVN||20261219083000", "EVN||soon")),
                Arguments.of("a bad date in a field we do not read", MESSAGE.replace("CB|20261219083000", "CB|soon")),
                Arguments.of("a weight without a type", MESSAGE + "OBX|1||WT||70||||||F\r"),
                Arguments.of("a weight of a type that does not exist", MESSAGE + "OBX|1|XX|WT||70||||||F\r"),
                Arguments.of("other kinds of identifier",
                        MESSAGE.replace("12345^^^HOSP_A^MR", "999-00-0000^^^USSSA^SS~12345^^^HOSP_A^MR")),
                Arguments.of("a record number from an authority we do not know",
                        MESSAGE.replace("12345^^^HOSP_A^MR", "777^^^ELSEWHERE^MR~12345^^^HOSP_A^MR")),
                Arguments.of("the same record number twice",
                        MESSAGE.replace("12345^^^HOSP_A^MR", "12345^^^HOSP_A^MR~12345^^^HOSP_A^MR")),
                Arguments.of("a processing mode, which is not read", MESSAGE.replace("|P|", "|P^I|")),
                Arguments.of("the original acknowledgment mode, stated", MESSAGE.replace("2.5.1", "2.5.1|||NE|AL")),
                Arguments.of("deleted acknowledgment fields", MESSAGE.replace("2.5.1", "2.5.1|||\"\"|\"\"")),
                Arguments.of("other separators", MESSAGE.replace('|', '#').replace('^', '*')));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("acceptableVariations")
    void accepts(String description, String message) {
        ParsedMessage parsed = parse(message);

        assertThat(parsed.issues()).isEmpty();
        assertThat(((Admission) parsed.content()).medicalRecordNumber().value()).isEqualTo("12345");
    }

    static Stream<Arguments> problems() {
        return Stream.of(
                Arguments.of("not HL7", "hello", Code.UNREADABLE, "MSH"),
                Arguments.of("only a segment name", "MSH|", Code.UNREADABLE, "MSH"),
                Arguments.of("line feeds", MESSAGE.replace("\r", "\r\n"), Code.UNREADABLE, "MSH"),
                Arguments.of("an unknown sender", MESSAGE.replace("ADT1", "ADT9"), Code.UNKNOWN_SOURCE, "MSH-3"),
                Arguments.of("another event", MESSAGE.replace("ADT^A01^ADT_A01", "ADT^A02^ADT_A02"), Code.UNSUPPORTED, "MSH-9"),
                Arguments.of("another message", MESSAGE.replace("ADT^A01^ADT_A01", "ORM^O01^ORM_O01"), Code.UNSUPPORTED, "MSH-9"),
                Arguments.of("an event of another message", MESSAGE.replace("ADT^A01^ADT_A01", "ORU^A01^ADT_A01"), Code.UNSUPPORTED, "MSH-9"),
                Arguments.of("a conflicting structure", MESSAGE.replace("^ADT_A01", "^ADT_A05"), Code.UNSUPPORTED, "MSH-9"),
                Arguments.of("another version", MESSAGE.replace("2.5.1", "2.3"), Code.UNSUPPORTED, "MSH-12"),
                Arguments.of("an unsupported character set", MESSAGE.replace("2.5.1", "2.5.1||||||8859/15"), Code.UNSUPPORTED, "MSH-18"),
                Arguments.of("a training message", MESSAGE.replace("|P|", "|T|"), Code.UNSUPPORTED, "MSH-11"),
                Arguments.of("a debugging message", MESSAGE.replace("|P|", "|D|"), Code.UNSUPPORTED, "MSH-11"),
                Arguments.of("a processing ID in lower case", MESSAGE.replace("|P|", "|p|"), Code.UNSUPPORTED, "MSH-11"),
                Arguments.of("no processing ID", MESSAGE.replace("|P|", "||"), Code.MISSING_VALUE, "MSH-11"),
                Arguments.of("a deleted processing ID", MESSAGE.replace("|P|", "|\"\"|"), Code.MISSING_VALUE, "MSH-11"),
                Arguments.of("only a processing mode", MESSAGE.replace("|P|", "|^T|"), Code.MISSING_VALUE, "MSH-11"),
                Arguments.of("enhanced acknowledgment mode", MESSAGE.replace("2.5.1", "2.5.1|||AL|NE"), Code.UNSUPPORTED, "MSH-15"),
                Arguments.of("enhanced mode with both answers", MESSAGE.replace("2.5.1", "2.5.1|||AL|AL"), Code.UNSUPPORTED, "MSH-15"),
                Arguments.of("only the first acknowledgment field", MESSAGE.replace("2.5.1", "2.5.1|||NE"), Code.UNSUPPORTED, "MSH-15"),
                Arguments.of("only the second acknowledgment field", MESSAGE.replace("2.5.1", "2.5.1||||AL"), Code.UNSUPPORTED, "MSH-15"),
                Arguments.of("no control ID", MESSAGE.replace("MSG00001", ""), Code.MISSING_VALUE, "MSH-10"),
                Arguments.of("an oversized control ID", MESSAGE.replace("MSG00001", "9".repeat(200)), Code.INVALID_VALUE, "MSH-10"),
                Arguments.of("a control character in the control ID", MESSAGE.replace("MSG00001", "A\0B"), Code.INVALID_VALUE, "MSH-10"),
                Arguments.of("no patient", MESSAGE.replace(PID + "\r", ""), Code.MISSING_VALUE, "PID"),
                Arguments.of("no visit", MESSAGE.replace(PV1 + "\r", ""), Code.MISSING_VALUE, "PV1"),
                Arguments.of("no identifiers", MESSAGE.replace("12345^^^HOSP_A^MR", ""), Code.MISSING_VALUE, "PID-3"),
                Arguments.of("an identifier of unstated type", MESSAGE.replace("12345^^^HOSP_A^MR", "12345^^^HOSP_A"), Code.MISSING_VALUE, "PID-3"),
                Arguments.of("a deleted record number", MESSAGE.replace("12345^^^HOSP_A^MR", "\"\"^^^HOSP_A^MR"), Code.MISSING_VALUE, "PID-3"),
                Arguments.of("a record number without an authority", MESSAGE.replace("12345^^^HOSP_A^MR", "12345^^^^MR"), Code.UNKNOWN_AUTHORITY, "PID-3"),
                Arguments.of("a record number from a stranger", MESSAGE.replace("12345^^^HOSP_A^MR", "12345^^^ELSEWHERE^MR"), Code.UNKNOWN_AUTHORITY, "PID-3"),
                Arguments.of("two record numbers", MESSAGE.replace("12345^^^HOSP_A^MR", "12345^^^HOSP_A^MR~67890^^^HOSP_A^MR"), Code.AMBIGUOUS_PATIENT, "PID-3"),
                Arguments.of("one number from two known authorities", MESSAGE.replace("12345^^^HOSP_A^MR", "12345^^^HOSP_A^MR~12345^^^CLINIC^MR"), Code.AMBIGUOUS_PATIENT, "PID-3"),
                Arguments.of("no visit number", MESSAGE.replace("V9001", ""), Code.MISSING_VALUE, "PV1-19"),
                Arguments.of("one separator too few before the visit number", MESSAGE.replace("||||||||||||||||V9001", "|||||||||||||||V9001"), Code.MISSING_VALUE, "PV1-19"),
                Arguments.of("a visit number from a stranger", MESSAGE.replace("V9001^^^HOSP_A", "V9001^^^ELSEWHERE"), Code.UNKNOWN_AUTHORITY, "PV1-19"),
                Arguments.of("no patient class", MESSAGE.replace("PV1|1|I|", "PV1|1||"), Code.MISSING_VALUE, "PV1-2"),
                Arguments.of("an update with the structure of a discharge", UPDATE.replace("^ADT_A01", "^ADT_A03"), Code.UNSUPPORTED, "MSH-9"),
                Arguments.of("a discharge with the structure of an admission", DISCHARGE.replace("^ADT_A03", "^ADT_A01"), Code.UNSUPPORTED, "MSH-9"),
                Arguments.of("a discharge without a visit", DISCHARGE.replace(PV1 + "\r", ""), Code.MISSING_VALUE, "PV1"),
                Arguments.of("a discharge without a visit number", DISCHARGE.replace("V9001", ""), Code.MISSING_VALUE, "PV1-19"),
                Arguments.of("a discharge without a record number", DISCHARGE.replace("12345^^^HOSP_A^MR", ""), Code.MISSING_VALUE, "PID-3"),
                Arguments.of("a cancelled discharge with the structure of a discharge", CANCELLED_DISCHARGE.replace("^ADT_A01", "^ADT_A03"), Code.UNSUPPORTED, "MSH-9"),
                Arguments.of("a cancelled discharge without a visit", CANCELLED_DISCHARGE.replace(PV1 + "\r", ""), Code.MISSING_VALUE, "PV1"),
                Arguments.of("a cancelled discharge without a visit number", CANCELLED_DISCHARGE.replace("V9001", ""), Code.MISSING_VALUE, "PV1-19"),
                Arguments.of("a cancelled admission with the structure of an admission", CANCELLED_ADMISSION.replace("^ADT_A09", "^ADT_A01"), Code.UNSUPPORTED, "MSH-9"),
                Arguments.of("a cancelled admission without a visit", CANCELLED_ADMISSION.replace(PV1 + "\r", ""), Code.MISSING_VALUE, "PV1"),
                Arguments.of("a cancelled admission without a visit number", CANCELLED_ADMISSION.replace("V9001", ""), Code.MISSING_VALUE, "PV1-19"),
                Arguments.of("an update without a record number", UPDATE.replace("12345^^^HOSP_A^MR", ""), Code.MISSING_VALUE, "PID-3"),
                Arguments.of("an update of a visit from a stranger", UPDATE.replace("V9001^^^HOSP_A", "V9001^^^ELSEWHERE"), Code.UNKNOWN_AUTHORITY, "PV1-19"),
                Arguments.of("an update of a visit without a patient class", UPDATE.replace("PV1|1|I|", "PV1|1||"), Code.MISSING_VALUE, "PV1-2"));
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

    /** An installation for training must not use real messages either. */
    @Test
    void acceptsOnlyTheConfiguredProcessingId() {
        MessageParser training = parserFor("T");

        assertThat(training.parse(MESSAGE.replace("|P|", "|T|").getBytes(StandardCharsets.UTF_8)).issues()).isEmpty();
        assertThat(training.parse(MESSAGE.getBytes(StandardCharsets.UTF_8)).issues()).singleElement()
                .extracting(MessageIssue::description)
                .isEqualTo("This installation accepts only the processing ID T");
    }

    @Test
    void doesNotQuoteTheProcessingIdOfTheSender() {
        assertThat(parse(MESSAGE.replace("|P|", "|SECRET|")).issues()).singleElement()
                .extracting(MessageIssue::description).asString().doesNotContain("SECRET");
    }

    @Test
    void reportsEveryProblemAtOnce() {
        ParsedMessage parsed = parse(MESSAGE
                .replace("MSG00001", "")
                .replace("12345^^^HOSP_A^MR", "")
                .replace("PV1|1|I|", "PV1|1||")
                .replace("V9001", ""));

        assertThat(parsed.issues()).extracting(MessageIssue::location)
                .containsExactlyInAnyOrder("MSH-10", "PID-3", "PV1-2", "PV1-19");
    }

    /** A rejected message still has to be traceable to its sender. */
    @Test
    void keepsTheSourceAndControlIdOfARejectedMessage() {
        ParsedMessage parsed = parse(MESSAGE.replace("ADT^A01^ADT_A01", "ADT^A02"));

        assertThat(parsed.source()).isEqualTo("hospital-a");
        assertThat(parsed.controlId()).isEqualTo("MSG00001");
    }

    @Test
    void decodesTheCharacterSetNamedInTheHeader() {
        String message = MESSAGE.replace("2.5.1", "2.5.1||||||8859/1").replace("Example", "M\u00fcller");

        assertThat(parse(message, StandardCharsets.ISO_8859_1).issues()).isEmpty();
    }

    @Test
    void rejectsBytesThatDoNotMatchTheCharacterSet() {
        String message = MESSAGE.replace("Example", "M\u00fcller");

        assertThat(parse(message, StandardCharsets.ISO_8859_1).issues()).singleElement()
                .extracting(MessageIssue::location).isEqualTo("MSH-18");
    }

    private Admission admission(String message) {
        return (Admission) parse(message).content();
    }

    private ParsedMessage parse(String message) {
        return parse(message, StandardCharsets.UTF_8);
    }

    private ParsedMessage parse(String message, Charset characterSet) {
        return parser.parse(message.getBytes(characterSet));
    }
}
