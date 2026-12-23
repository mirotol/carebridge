package io.github.mirotol.carebridge.hl7;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import io.github.mirotol.carebridge.hl7.FieldValue.Absent;
import io.github.mirotol.carebridge.hl7.FieldValue.Deleted;
import io.github.mirotol.carebridge.hl7.FieldValue.Present;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageIssue.Code;

class LabResultsReaderTest {

    private static final String MSH = "MSH|^~\\&|LAB1|HOSP_A|CAREBRIDGE|CB|20261219104500||ORU^R01^ORU_R01|LAB1|P|2.5.1";
    private static final String PID = "PID|1||12345^^^HOSP_A^MR||Example^Ada||19700517|F";
    private static final String PV1 = "PV1|1|I|||||||||||||||||V9001^^^HOSP_A^VN";
    private static final String ORC = "ORC|RE||L1^LAB1";
    private static final String OBR =
            "OBR|1||L1^LAB1|24326-1^Electrolytes^LN|||202612190905|202612190910||||||||||||||20261219104000||CH|F";
    private static final String SODIUM = "OBX|1|NM|2951-2^Sodium^LN||139|mmol/L^^UCUM|136-145|N|||F|||202612190907";
    private static final String POTASSIUM = "OBX|2|NM|2823-3^Potassium^LN||5.30|mmol/L^^UCUM|3.50-5.10|H~A|||F";
    private static final String MESSAGE = message(MSH, PID, PV1, ORC, OBR, SODIUM, POTASSIUM);

    @Test
    void readsAnOrderWithItsResults() {
        LabResults results = LabMessages.read(MESSAGE);

        assertThat(results.medicalRecordNumber())
                .isEqualTo(new AssignedIdentifier("https://hospital-a.example/mrn", "12345"));
        assertThat(results.birthDate()).isEqualTo(new Present<>("19700517"));
        assertThat(results.visitNumber())
                .isEqualTo(new AssignedIdentifier("https://hospital-a.example/visit", "V9001"));
        assertThat(results.timeZone()).isEqualTo(LabMessages.LABORATORY.timeZone());
        assertThat(results.warnings()).isEmpty();
        assertThat(results.orders()).singleElement().satisfies(order -> {
            assertThat(order.location()).isEqualTo("OBR[1]");
            assertThat(order.fillerOrderNumber())
                    .isEqualTo(new AssignedIdentifier("https://hospital-a.example/lab1/order", "L1"));
            assertThat(order.service()).isEqualTo(loinc("24326-1", "Electrolytes"));
            assertThat(order.observedFrom()).isEqualTo(new Present<>("202612190905"));
            assertThat(order.observedUntil()).isEqualTo(new Present<>("202612190910"));
            assertThat(order.reportedAt()).isEqualTo(new Present<>("20261219104000"));
            assertThat(order.serviceSection()).isEqualTo(new Present<>("CH"));
            assertThat(order.status()).isEqualTo("F");
            assertThat(order.results()).containsExactly(
                    new LabResult("OBX[1]", result("L1/LN/2951-2/1"), loinc("2951-2", "Sodium"),
                            new Present<>(new ObservationValue.Numeric("139")), ucum("mmol/L"),
                            new Present<>("136-145"), List.of("N"), "F", new Present<>("202612190907")),
                    new LabResult("OBX[2]", result("L1/LN/2823-3/1"), loinc("2823-3", "Potassium"),
                            new Present<>(new ObservationValue.Numeric("5.30")), ucum("mmol/L"),
                            new Present<>("3.50-5.10"), List.of("H", "A"), "F", new Absent<>()));
        });
    }

    @Test
    void countsSegmentsThroughTheWholeMessage() {
        LabResults results = LabMessages.read(message(
                MSH, PID, OBR, SODIUM, POTASSIUM, OBR.replace("L1^", "L2^"), "ZXX|local", SODIUM));

        assertThat(results.orders()).extracting(LabOrder::location).containsExactly("OBR[1]", "OBR[2]");
        assertThat(results.orders()).flatExtracting(LabOrder::results).extracting("location")
                .containsExactly("OBX[1]", "OBX[2]", "OBX[3]");
    }

    @ParameterizedTest
    @CsvSource({
            // OBR-3,     ORC-3
            "L1^LAB1,     ''",
            "'',          L1^LAB1",
            "L1^LAB1,     L1",
            "L1,          L1^LAB1"})
    void findsTheOrderNumberInEitherSegment(String inObr, String inOrc) {
        LabResults results = LabMessages.read(message(
                MSH, PID, "ORC|RE||" + inOrc, OBR.replace("L1^LAB1", inObr), SODIUM));

        assertThat(results.orders().getFirst().fillerOrderNumber().value()).isEqualTo("L1");
    }

    /** A wrong answer here would mix up two results, or fail to recognize a correction. */
    @Test
    void givesEachResultAnIdentifierOfItsOwn() {
        List<String> tests = List.of("A^t^L||", "A^t^L|2|", "A^t^LN||", "A^t||", "B^t^L||", "A/L^t||", "A^t^L%2F1||",
                "A^t^L/1||", "A^t^L/A||", "A+1^t^L||", "A 1^t^L||", "a^t^L||",
                // These two would be the same if the parts were simply joined with a slash.
                "A^t^L|1/1|", "A/1^t^L||");
        String[] segments = Stream.concat(
                Stream.of(MSH, PID, OBR), tests.stream().map(test -> "OBX|1|ST|" + test + "x||||||F"))
                .toArray(String[]::new);

        List<LabResult> results = LabMessages.read(message(segments)).orders().getFirst().results();

        assertThat(results).hasSize(tests.size()).extracting(result -> result.identifier().value()).doesNotHaveDuplicates()
                .startsWith("L1/L/A/1", "L1/L/A/2", "L1/LN/A/1", "L1//A/1");
    }

    @ParameterizedTest
    @CsvSource({"''", "1", "'\"\"'"})
    void treatsAnEmptySubIdLikeOne(String subId) {
        assertThat(onlyResult("OBX|1|NM|2951-2^Sodium^LN|" + subId + "|139||||||F").identifier())
                .isEqualTo(result("L1/LN/2951-2/1"));
    }

    /** The laboratory may name the test differently tomorrow. */
    @Test
    void identifiesAResultByItsFirstCodeOnly() {
        assertThat(onlyResult("OBX|1|NM|NA^Na^L^2951-2^Sodium^LN||139||||||F").identifier())
                .isEqualTo(onlyResult("OBX|1|NM|NA^Natrium^L||139||||||F").identifier());
    }

    @Test
    void readsBothCodesAndTheirSystems() {
        assertThat(onlyResult("OBX|1|NM|NA^Na^L^2951-2^Sodium^LN||139||||||F").test()).isEqualTo(new CodedText(List.of(
                new CodedText.Code("NA", "Na", "https://hospital-a.example/lab1/code"),
                new CodedText.Code("2951-2", "Sodium", "http://loinc.org")), null));
        assertThat(onlyResult("OBX|1|NM|NA^Na^99OTHER||139||||||F").test())
                .isEqualTo(new CodedText(List.of(new CodedText.Code("NA", "Na", null)), null));
    }

    static Stream<Arguments> values() {
        return Stream.of(
                Arguments.of("NM||5.10|", new ObservationValue.Numeric("5.10")),
                Arguments.of("SN||>^100|", new ObservationValue.Structured(">", "100", null, null)),
                Arguments.of("SN||^1^:^128|", new ObservationValue.Structured(null, "1", ":", "128")),
                Arguments.of("ST||clear & bright|", new ObservationValue.Text("clear & bright")),
                Arguments.of("ST||10\\S\\9|", new ObservationValue.Text("10^9")),
                Arguments.of("TX||  one~ two~~four|", new ObservationValue.Text("  one\n two\n\nfour")),
                Arguments.of("FT||one\\.br\\two\\.sp\\three|", new ObservationValue.Text("one\ntwo\nthree")),
                Arguments.of("CE||NEG^Negative^L|", new ObservationValue.Coded(new CodedText(List.of(
                        new CodedText.Code("NEG", "Negative", "https://hospital-a.example/lab1/code")), null))),
                Arguments.of("CWE||^^^^^^^^as written|", new ObservationValue.Coded(new CodedText(List.of(), "as written"))));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("values")
    void readsValues(String typeAndValue, ObservationValue expected) {
        LabResult result = onlyResult("OBX|1|" + typeAndValue.replace("||", "|2951-2^t^LN||") + "|||||F");

        assertThat(result.value()).isEqualTo(new Present<>(expected));
    }

    @Test
    void tellsADeletedValueFromAnAbsentOne() {
        for (String type : List.of("NM", "SN", "ST", "CE")) {
            assertThat(onlyResult("OBX|1|" + type + "|2951-2^t^LN||\"\"||||||X").value()).isEqualTo(new Deleted<>());
            assertThat(onlyResult("OBX|1|" + type + "|2951-2^t^LN||||||||X").value()).isEqualTo(new Absent<>());
        }
        assertThat(onlyResult("OBX|1|FT|2951-2^t^LN||\\.br\\||||||X").value()).isEqualTo(new Absent<>());
    }

    /** The standard asks for a type only if there can be a value. */
    @Test
    void needsNoTypeWithoutAValue() {
        assertThat(onlyResult("OBX|1||2951-2^t^LN||||||||X").value()).isEqualTo(new Absent<>());
    }

    @Test
    void joinsATextThatContinuesOverSeveralSegments() {
        LabResult result = onlyResult(
                "OBX|1|TX|600-7^Culture^LN||No growth.||||||P",
                "OBX|2|TX|600-7^Culture^LN|1|  Incubation continues.",
                "OBX|3|ST|600-7^Culture^LN||Third line||||||P");

        assertThat(result.location()).isEqualTo("OBX[1]");
        assertThat(result.value()).isEqualTo(new Present<>(
                new ObservationValue.Text("No growth.\n  Incubation continues.\nThird line")));
        assertThat(result.status()).isEqualTo("P");
    }

    static Stream<Arguments> warnings() {
        return Stream.of(
                Arguments.of("notes about the patient", MESSAGE.replace(PV1, "NTE|1||fasting\r" + PV1), "PID"),
                Arguments.of("notes about an order", MESSAGE.replace(SODIUM, "NTE|1||hemolyzed\rNTE|2||twice\r" + SODIUM), "OBR[1]"),
                Arguments.of("notes about a result", MESSAGE.replace(POTASSIUM, POTASSIUM + "\rNTE|1||hemolyzed"), "OBX[2]"),
                Arguments.of("a visit number from a stranger", MESSAGE.replace("V9001^^^HOSP_A", "V9001^^^ELSEWHERE"), "PV1-19"),
                Arguments.of("formatting in a text", MESSAGE.replace("|NM|2951-2^Sodium^LN||139|mmol/L^^UCUM|", "|FT|2951-2^Sodium^LN||\\H\\139\\N\\||"), "OBX[1]-5"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("warnings")
    void warnsAboutWhatItLeavesOut(String description, String message, String location) {
        assertThat(LabMessages.read(message).warnings()).singleElement().satisfies(warning -> {
            assertThat(warning.isError()).isFalse();
            assertThat(warning.location()).isEqualTo(location);
        });
    }

    @Test
    void acceptsWhatMayBeMissing() {
        LabResults noVisit = LabMessages.read(message(MSH, PID, OBR, SODIUM));
        LabResults noResults = LabMessages.read(message(MSH, PID, OBR.replace("|F", "|X")));
        LabResults emptyNote = LabMessages.read(message(MSH, PID, OBR, SODIUM, "NTE|1||"));

        assertThat(noVisit.visitNumber()).isNull();
        assertThat(noResults.orders().getFirst().results()).isEmpty();
        assertThat(emptyNote.warnings()).isEmpty();
    }

    static Stream<Arguments> problems() {
        return Stream.of(
                Arguments.of("another structure", MESSAGE.replace("^ORU_R01", "^ADT_A01"), Code.UNSUPPORTED, "MSH-9"),
                Arguments.of("no patient", message(MSH, OBR, SODIUM), Code.MISSING_VALUE, "PID"),
                Arguments.of("no record number", MESSAGE.replace("12345^^^HOSP_A^MR", ""), Code.MISSING_VALUE, "PID-3"),
                Arguments.of("two patients", MESSAGE + message(PID.replace("12345", "67890"), OBR.replace("L1^", "L2^"), SODIUM), Code.AMBIGUOUS_PATIENT, "PID"),
                Arguments.of("no order", message(MSH, PID), Code.MISSING_VALUE, "OBR"),
                Arguments.of("an order without OBR", message(MSH, PID, OBR, SODIUM, ORC.replace("L1", "L2")), Code.MISSING_VALUE, "OBR[2]"),
                Arguments.of("a result before its order", message(MSH, PID, SODIUM, OBR), Code.UNREADABLE, "MSH"),
                Arguments.of("a visit between the results", message(MSH, PID, OBR, SODIUM, PV1, POTASSIUM), Code.UNREADABLE, "MSH"),
                Arguments.of("a segment name in lower case", message(MSH, PID, OBR, SODIUM.replace("OBX", "obx")), Code.UNREADABLE, "MSH"),
                Arguments.of("a result after the specimen", message(MSH, PID, OBR, SODIUM, "SPM|1", POTASSIUM), Code.UNSUPPORTED, "OBX[2]"),
                Arguments.of("more to come in another message", MESSAGE + "DSC|X1\r", Code.UNSUPPORTED, "MSH-14"),
                Arguments.of("the rest of another message", MESSAGE.replace("|2.5.1", "|2.5.1||X1"), Code.UNSUPPORTED, "MSH-14"),
                Arguments.of("no order number", message(MSH, PID, OBR.replace("L1^LAB1", ""), SODIUM), Code.MISSING_VALUE, "OBR[1]-3"),
                Arguments.of("different order numbers", MESSAGE.replace(ORC, "ORC|RE||L9^LAB1"), Code.INVALID_VALUE, "OBR[1]-3"),
                Arguments.of("different authorities of one number", MESSAGE.replace(ORC, "ORC|RE||L1^LAB9"), Code.INVALID_VALUE, "OBR[1]-3"),
                Arguments.of("an order number without an authority", message(MSH, PID, OBR.replace("^LAB1", ""), SODIUM), Code.UNKNOWN_AUTHORITY, "OBR[1]-3"),
                Arguments.of("an order number from a stranger", MESSAGE.replace("^LAB1|", "^LAB9|").replace("^LAB1\r", "^LAB9\r"), Code.UNKNOWN_AUTHORITY, "OBR[1]-3"),
                Arguments.of("one order number twice", MESSAGE + message(OBR, SODIUM), Code.INVALID_VALUE, "OBR[2]-3"),
                Arguments.of("no service", MESSAGE.replace("24326-1^Electrolytes^LN", ""), Code.MISSING_VALUE, "OBR[1]-4"),
                Arguments.of("no status of the order", MESSAGE.replace("|CH|F", "|CH|"), Code.MISSING_VALUE, "OBR[1]-25"),
                Arguments.of("two statuses of the order", MESSAGE.replace("|CH|F", "|CH|F~P"), Code.UNSUPPORTED, "OBR[1]-25"),
                Arguments.of("no test", MESSAGE.replace("2823-3^Potassium^LN", ""), Code.MISSING_VALUE, "OBX[2]-3"),
                Arguments.of("a test without a code", MESSAGE.replace("2823-3^Potassium^LN", "^Potassium"), Code.MISSING_VALUE, "OBX[2]-3"),
                Arguments.of("a test code with a subcomponent", MESSAGE.replace("2823-3^", "2823-3&IMP^"), Code.INVALID_VALUE, "OBX[2]-3"),
                Arguments.of("a test code that is too long", MESSAGE.replace("2823-3^", "2".repeat(200) + "^"), Code.INVALID_VALUE, "OBX[2]-3"),
                Arguments.of("no status of a result", MESSAGE.replace("|H~A|||F", "|H~A|||"), Code.MISSING_VALUE, "OBX[2]-11"),
                Arguments.of("a value without a type", MESSAGE.replace("OBX|2|NM|", "OBX|2||"), Code.MISSING_VALUE, "OBX[2]-2"),
                Arguments.of("a type that we do not support", MESSAGE.replace("OBX|2|NM|", "OBX|2|DT|"), Code.UNSUPPORTED, "OBX[2]-2"),
                Arguments.of("a type that does not exist", MESSAGE.replace("OBX|2|NM|", "OBX|2|XX|"), Code.UNSUPPORTED, "OBX[2]-2"),
                Arguments.of("two numbers", MESSAGE.replace("|5.30|", "|5.30~5.40|"), Code.UNSUPPORTED, "OBX[2]-5"),
                Arguments.of("an unescaped separator in a text", MESSAGE.replace("|NM|2823-3^Potassium^LN||5.30|mmol/L^^UCUM|", "|ST|2823-3^Potassium^LN||10^9||"), Code.INVALID_VALUE, "OBX[2]-5"),
                Arguments.of("an unescaped separator in a unit", MESSAGE.replace("|5.30|mmol/L^^UCUM|", "|5.30|10^9/L|"), Code.INVALID_VALUE, "OBX[2]-6"),
                Arguments.of("an unescaped separator in a range", MESSAGE.replace("3.50-5.10", "3.50^5.10"), Code.INVALID_VALUE, "OBX[2]-7"),
                Arguments.of("a control character", MESSAGE.replace("3.50-5.10", "3.50\0005.10"), Code.INVALID_VALUE, "OBX[2]-7"),
                Arguments.of("one test twice", MESSAGE.replace("2823-3^Potassium^LN|", "2951-2^Sodium^LN|1"), Code.INVALID_VALUE, "OBX[2]-3"),
                Arguments.of("a number that continues as text", MESSAGE + "OBX|3|TX|2823-3^Potassium^LN||hemolyzed\r", Code.INVALID_VALUE, "OBX[3]-3"),
                Arguments.of("a text whose status changes", message(MSH, PID, OBR, "OBX|1|TX|1^t^L||a||||||F", "OBX|2|TX|1^t^L||b||||||P"), Code.INVALID_VALUE, "OBX[2]-3"),
                Arguments.of("a text whose flag changes", message(MSH, PID, OBR, "OBX|1|TX|1^t^L||a||||||F", "OBX|2|TX|1^t^L||b|||A|||F"), Code.INVALID_VALUE, "OBX[2]-3"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("problems")
    void rejects(String description, String message, Code code, String location) {
        var issues = new ArrayList<MessageIssue>();

        LabMessages.read(message, LabMessages.LABORATORY, issues);

        assertThat(issues).singleElement().satisfies(issue -> {
            assertThat(issue.isError()).isTrue();
            assertThat(issue.code()).isEqualTo(code);
            assertThat(issue.location()).isEqualTo(location);
        });
    }

    @Test
    void reportsEveryProblemAtOnceWithoutQuotingTheMessage() {
        var issues = new ArrayList<MessageIssue>();
        String message = message(MSH, PID.replace("12345", ""),
                "OBR|1||L1^SECRET|||||||||||||||||||||", "OBX|1|SECRET|^SECRET||SECRET|10^9/SECRET",
                "OBR|2||L1^LAB1|X^SECRET^LN|||||||||||||||||||||F", "OBX|2|ST|X^SECRET^LN||SECRET^SECRET||||||F");

        LabMessages.read(message, LabMessages.LABORATORY, issues);

        assertThat(issues).extracting(MessageIssue::location).containsExactlyInAnyOrder("PID-3",
                "OBR[1]-3", "OBR[1]-4", "OBR[1]-25", "OBX[1]-2", "OBX[1]-3", "OBX[1]-6", "OBX[1]-11", "OBX[2]-5");
        assertThat(issues.toString()).doesNotContain("SECRET");
    }

    @Test
    void keepsCountingAfterAnOrderThatItCannotRead() {
        var issues = new ArrayList<MessageIssue>();

        LabMessages.read(message(MSH, PID, ORC.replace("L1", "L2"), SODIUM, ORC, OBR, "OBX|1|DT|A^a^L||2026||||||F"),
                LabMessages.LABORATORY, issues);

        assertThat(issues).extracting(MessageIssue::location).containsExactly("OBR[1]", "OBX[2]-2");
    }

    @Test
    void rejectsResultsFromASourceWithoutSettingsForThem() {
        var issues = new ArrayList<MessageIssue>();
        var admissionsOnly = new Hl7Properties.Source("LAB1", "HOSP_A", LabMessages.LABORATORY.timeZone(), null,
                Map.of("HOSP_A", "https://hospital-a.example/mrn"), null, null, null, null);

        LabMessages.read(MESSAGE, admissionsOnly, issues);

        assertThat(issues).singleElement().extracting(MessageIssue::location).isEqualTo("OBR[1]-3");
    }

    private static LabResult onlyResult(String... observations) {
        LabResults results = LabMessages.read(message(MSH, PID, OBR) + message(observations));
        assertThat(results.warnings()).isEmpty();
        assertThat(results.orders().getFirst().results()).hasSize(1);
        return results.orders().getFirst().results().getFirst();
    }

    private static String message(String... segments) {
        return String.join("\r", segments) + "\r";
    }

    private static AssignedIdentifier result(String value) {
        return new AssignedIdentifier("https://hospital-a.example/lab1/result", value);
    }

    private static CodedText loinc(String code, String text) {
        return new CodedText(List.of(new CodedText.Code(code, text, "http://loinc.org")), null);
    }

    private static CodedText ucum(String code) {
        return new CodedText(List.of(new CodedText.Code(code, null, "http://unitsofmeasure.org")), null);
    }
}
