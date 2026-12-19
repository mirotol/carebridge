package io.github.mirotol.carebridge.mapping;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Observation.ObservationStatus;
import org.hl7.fhir.r4.model.Reference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import ca.uhn.fhir.model.api.TemporalPrecisionEnum;
import io.github.mirotol.carebridge.hl7.LabMessages;
import io.github.mirotol.carebridge.messaging.MessageIssue.Code;

class ResultRulesTest {

    private static final Reference PATIENT = new Reference("Patient/1");
    private static final String SAME = "5.30|mmol/L^^UCUM|3.50-5.10|H";
    private static final String OTHER = "4.30|mmol/L^^UCUM|3.50-5.10|N";
    private static final List<String> CODES = List.of("F", "C", "P", "R", "S", "I", "X", "D", "W");

    /**
     * The whole table. A row is what the result was before, a column is the status in the message, and the
     * cell is what the result becomes. "stays" leaves it as it is, and "!" is a warning.
     */
    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', textBlock = """
            # before         | F, same   | F, other  | C          | P           | R           | S           | I          | X         | D                | W
            none             | final     | final     | corrected! | preliminary | preliminary | preliminary | registered | cancelled | stays!           | stays!
            registered       | final     | final     | corrected! | preliminary | preliminary | preliminary | registered | cancelled | entered-in-error | entered-in-error
            preliminary      | final     | final     | corrected! | preliminary | preliminary | preliminary | refused    | cancelled | entered-in-error | entered-in-error
            cancelled        | final     | final     | corrected! | preliminary | preliminary | preliminary | registered | cancelled | entered-in-error | entered-in-error
            final            | final     | refused   | corrected  | refused     | refused     | refused     | refused    | refused   | entered-in-error | entered-in-error
            corrected        | corrected | refused   | corrected  | refused     | refused     | refused     | refused    | refused   | entered-in-error | entered-in-error
            amended          | amended   | refused   | corrected  | refused     | refused     | refused     | refused    | refused   | entered-in-error | entered-in-error
            unknown          | final     | refused   | corrected  | refused     | refused     | refused     | refused    | refused   | entered-in-error | entered-in-error
            entered-in-error | corrected | corrected | corrected  | preliminary | preliminary | preliminary | stays!     | stays!    | entered-in-error | entered-in-error
            """)
    void decidesWhatBecomesOfAResult(String before, String finalSame, String finalOther, String c, String p, String r,
            String s, String i, String x, String d, String w) {
        Observation existing = before.equals("none") ? null : existing(ObservationStatus.fromCode(before));

        assertThat(outcome(message("F", SAME), existing)).as("F, same").isEqualTo(finalSame);
        assertThat(outcome(message("F", OTHER), existing)).as("F, other").isEqualTo(finalOther);
        List<String> expected = List.of(c, p, r, s, i, x, d, w);
        for (int column = 0; column < expected.size(); column++) {
            String code = CODES.get(column + 1);
            assertThat(outcome(message(code, withoutOutcome(code) ? "" : OTHER), existing))
                    .as(code).isEqualTo(expected.get(column));
        }
    }

    private static String outcome(ObservationChanges change, Observation existing) {
        ResultRules.Decision decision = ResultRules.decide(change, existing);
        if (decision.isRefused()) {
            assertThat(decision.status()).isNull();
            assertThat(decision.issue().code()).isEqualTo(Code.CONFLICTING_RESULT);
            assertThat(decision.issue().location()).isEqualTo("OBX[1]-11");
            return "refused";
        }
        return (decision.status() == null ? "stays" : decision.status().toCode()) + (decision.issue() == null ? "" : "!");
    }

    /** CareBridge repeats an attempt if it does not know whether the first one arrived. */
    @ParameterizedTest
    @MethodSource("statuses")
    void changesNothingWhenTheSameMessageIsUsedAgain(ObservationStatus before) {
        for (String code : CODES) {
            for (String content : List.of(SAME, OTHER, "")) {
                if (content.isEmpty() && !withoutOutcome(code)) {
                    continue;
                }
                Observation result = before == null ? null : existing(before);
                ObservationChanges change = message(code, content);
                ResultRules.Decision first = ResultRules.decide(change, result);
                if (first.isRefused() || first.status() == null) {
                    continue;
                }
                result = result == null ? new Observation() : result;
                change.applyTo(result, first.status(), PATIENT, null);

                ResultRules.Decision second = ResultRules.decide(change, result);

                Observation after = result.copy();
                assertThat(second.isRefused()).as("%s %s", code, content).isFalse();
                change.applyTo(after, second.status(), PATIENT, null);
                assertThat(after.equalsDeep(result)).as("%s %s", code, content).isTrue();
            }
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"FINAL", "CORRECTED", "AMENDED"})
    void neverChangesAReleasedResultWithoutSayingSo(ObservationStatus before) {
        for (String code : CODES) {
            for (String content : List.of(SAME, OTHER, "4.30|||", "|||A")) {
                Observation result = existing(before);
                ObservationChanges change = message(code, content);
                ResultRules.Decision decision = ResultRules.decide(change, result);
                if (decision.status() == null) {
                    continue;
                }
                change.applyTo(result, decision.status(), PATIENT, null);

                boolean changed = !result.getValueQuantity().equalsDeep(existing(before).getValueQuantity());
                assertThat(changed && result.getStatus() != ObservationStatus.CORRECTED).as("%s %s", code, content)
                        .isFalse();
            }
        }
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = ';', textBlock = """
            another value;           5.31|mmol/L^^UCUM|3.50-5.10|H
            fewer digits;            5.3|mmol/L^^UCUM|3.50-5.10|H
            another unit;            5.30|mg/dL^^UCUM|3.50-5.10|H
            no unit;                 5.30||3.50-5.10|H
            another flag;            5.30|mmol/L^^UCUM|3.50-5.10|HH
            no flag;                 5.30|mmol/L^^UCUM|3.50-5.10|
            another reference range; 5.30|mmol/L^^UCUM|3.50-5.20|H
            no reference range;      5.30|mmol/L^^UCUM||H
            """)
    void countsAsOtherContent(String description, String content) {
        assertThat(message("F", content).hasSameContentAs(existing(ObservationStatus.FINAL))).isFalse();
    }

    @Test
    void comparesTheTimeWithItsPrecision() {
        Observation existing = existing(ObservationStatus.FINAL);

        assertThat(message("F", SAME, "202612190905-0500").hasSameContentAs(existing)).isTrue();
        // The same moment on another clock.
        assertThat(message("F", SAME, "202612191405+0000").hasSameContentAs(existing)).isTrue();
        assertThat(message("F", SAME, "202612190906").hasSameContentAs(existing)).isFalse();
        assertThat(message("F", SAME, "20261219").hasSameContentAs(existing)).isFalse();

        // In the library, a day is the same as midnight where the test runs.
        var midnight = new DateTimeType("2026-12-19");
        midnight.setPrecision(TemporalPrecisionEnum.SECOND);
        assertThat(DateTimes.isSame(midnight, new DateTimeType("2026-12-19"))).isFalse();
        assertThat(DateTimes.isSame(null, null)).isTrue();
        assertThat(DateTimes.isSame(null, midnight)).isFalse();
    }

    @Test
    void allowsAnotherNameForTheTest() {
        ObservationChanges renamed = firstOf(
                "OBX|1|NM|2823-3^POTASSIUM, SERUM^LN||" + SAME + "|||F");

        assertThat(outcome(renamed, existing(ObservationStatus.FINAL))).isEqualTo("final");
    }

    @ParameterizedTest
    @ValueSource(strings = {"D", "W"})
    void keepsAWithdrawnResultAsEvidenceWhateverTheMessageSays(String code) {
        for (String content : List.of("", SAME, OTHER, "\"\"|||", "|||A")) {
            Observation result = existing(ObservationStatus.FINAL);

            message(code, content, "20250101").applyTo(result, ObservationStatus.ENTEREDINERROR, PATIENT, null);

            assertThat(result.equalsDeep(existing(ObservationStatus.ENTEREDINERROR))).as(content).isTrue();
        }
    }

    @Test
    void removesThePreliminaryValueOfACancelledResult() {
        for (String content : List.of("", OTHER)) {
            Observation result = existing(ObservationStatus.PRELIMINARY);

            message("X", content).applyTo(result, ObservationStatus.CANCELLED, PATIENT, null);

            assertThat(result.getStatus()).isEqualTo(ObservationStatus.CANCELLED);
            assertThat(result.hasValue() || result.hasInterpretation() || result.hasReferenceRange()).isFalse();
        }
    }

    /** An empty OBX-5 says nothing about the value, so dropping the old one would be a guess. */
    @Test
    void refusesToReplaceAValueByAFlagAlone() {
        for (String code : List.of("C", "P", "F")) {
            ObservationStatus before = code.equals("C") ? ObservationStatus.FINAL : ObservationStatus.PRELIMINARY;

            assertThat(ResultRules.decide(message(code, "|||A"), existing(before))).satisfies(decision -> {
                assertThat(decision.isRefused()).isTrue();
                assertThat(decision.issue().location()).isEqualTo("OBX[1]-5");
            });
            assertThat(ResultRules.decide(message(code, "\"\"|||A"), existing(before)).isRefused())
                    .as("the sender says that the value must go").isFalse();
        }
        assertThat(ResultRules.decide(message("X", "|||A"), existing(ObservationStatus.PRELIMINARY)).isRefused()).isFalse();
        assertThat(ResultRules.decide(message("W", "|||A"), existing(ObservationStatus.FINAL)).isRefused()).isFalse();
        assertThat(ResultRules.decide(message("C", "|||A"), existing(ObservationStatus.ENTEREDINERROR)).isRefused())
                .isFalse();
    }

    /** A server may have an observation without a status, although FHIR requires one. */
    @Test
    void protectsAResultWithoutAStatus() {
        Observation existing = existing(ObservationStatus.FINAL);
        existing.setStatus(null);

        assertThat(outcome(message("F", SAME), existing)).isEqualTo("final");
        assertThat(outcome(message("F", OTHER), existing)).isEqualTo("refused");
        assertThat(outcome(message("P", SAME), existing)).isEqualTo("refused");
    }

    @Test
    void tellsTheSenderWhatToDoWithoutQuotingTheMessage() {
        String other = ResultRules.decide(message("F", OTHER), existing(ObservationStatus.FINAL)).issue().description();
        String late = ResultRules.decide(message("P", OTHER), existing(ObservationStatus.FINAL)).issue().description();

        assertThat(other).contains("status C").doesNotContain("4.30").doesNotContain("5.30");
        assertThat(late).contains("status C").contains("status W or D").doesNotContain("4.30").doesNotContain("5.30");
    }

    static Stream<ObservationStatus> statuses() {
        return Stream.concat(Stream.of((ObservationStatus) null),
                Arrays.stream(ObservationStatus.values()).filter(status -> status != ObservationStatus.NULL));
    }

    private static boolean withoutOutcome(String code) {
        return List.of("I", "X", "D", "W").contains(code);
    }

    private static Observation existing(ObservationStatus status) {
        var observation = new Observation();
        message("F", SAME).applyTo(observation, status, PATIENT, null);
        if (status == ObservationStatus.ENTEREDINERROR || status == ObservationStatus.CANCELLED) {
            // Neither of them writes a value itself.
            observation = existing(ObservationStatus.FINAL).setStatus(status);
        }
        return observation;
    }

    private static ObservationChanges message(String code, String content) {
        return message(code, content, "");
    }

    /** @param content OBX-5 to OBX-8 */
    private static ObservationChanges message(String code, String content, String observedAt) {
        return firstOf("OBX|1|NM|2823-3^Potassium^LN||" + (content.isEmpty() ? "|||" : content) + "|||" + code
                + "|||" + observedAt);
    }

    private static ObservationChanges firstOf(String observation) {
        MappedLabResults mapped = LabResultsMapper.map(LabMessages.readOrder(
                "OBR|1||L1^LAB1|24326-1^Electrolytes^LN|||202612190905||||||||||||||||||F", observation), unit -> true);
        assertThat(mapped.changes()).as("%s", mapped.issues()).isNotNull();
        return mapped.changes().reports().getFirst().observations().getFirst();
    }
}
