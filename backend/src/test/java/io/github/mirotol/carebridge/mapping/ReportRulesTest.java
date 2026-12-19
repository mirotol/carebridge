package io.github.mirotol.carebridge.mapping;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.DiagnosticReport.DiagnosticReportStatus;
import org.hl7.fhir.r4.model.Observation.ObservationStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import io.github.mirotol.carebridge.hl7.LabMessages;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageIssue.Code;

class ReportRulesTest {

    private static final List<String> CODES = List.of("F", "C", "P", "A", "R", "O", "I", "S", "X");

    /**
     * A row is what the report was before, a column is OBR-25, and the cell is what the report becomes. All
     * results are final and one of them is new. "!" is a warning.
     */
    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', textBlock = """
            # before         | F         | C          | P           | A          | R          | O           | I           | S           | X
            none             | final     | corrected! | preliminary | partial    | partial    | registered  | registered  | registered  | refused
            registered       | final     | corrected  | preliminary | partial    | partial    | registered  | registered  | registered  | refused
            partial          | final     | corrected  | preliminary | partial    | partial    | partial!     | partial!     | partial!     | refused
            preliminary      | final     | corrected  | preliminary | partial    | partial    | preliminary! | preliminary! | preliminary! | refused
            cancelled        | final     | corrected  | preliminary | partial    | partial    | registered  | registered  | registered  | refused
            unknown          | final     | corrected  | preliminary | partial    | partial    | registered  | registered  | registered  | refused
            entered-in-error | corrected | corrected  | preliminary | partial    | partial    | registered  | registered  | registered  | refused
            final            | appended  | corrected  | appended!   | appended!  | appended!  | appended!   | appended!   | appended!   | refused
            appended         | appended  | corrected  | appended!   | appended!  | appended!  | appended!   | appended!   | appended!   | refused
            amended          | amended   | corrected  | amended!    | amended!   | amended!   | amended!    | amended!    | amended!    | refused
            corrected        | corrected | corrected  | corrected!  | corrected! | corrected! | corrected!  | corrected!  | corrected!  | refused
            """)
    void decidesTheStatusOfAReport(String before, String f, String c, String p, String a, String r, String o, String i,
            String s, String x) {
        DiagnosticReport existing = before.equals("none") ? null : existing(DiagnosticReportStatus.fromCode(before));
        List<String> expected = List.of(f, c, p, a, r, o, i, s, x);
        for (int column = 0; column < expected.size(); column++) {
            assertThat(outcome(CODES.get(column), existing, true, ObservationStatus.FINAL, ObservationStatus.FINAL))
                    .as(CODES.get(column)).isEqualTo(expected.get(column));
        }
    }

    @ParameterizedTest(name = "{0}, OBR-25 {1}, results {2}")
    @CsvSource(delimiter = '|', textBlock = """
            # before         | OBR-25 | results                             | after
            # A corrected or withdrawn result shows in the report, whatever OBR-25 says.
            none             | F      | final, corrected                    | corrected
            final            | F      | final, corrected                    | corrected
            final            | P      | final, corrected                    | corrected!
            appended         | F      | final, entered-in-error             | corrected
            partial          | F      | final, entered-in-error             | corrected
            # The report was never final, and the laboratory says that it still is not.
            partial          | P      | preliminary, corrected              | preliminary
            # A report without any result that counts is withdrawn, whatever OBR-25 says.
            final            | F      | entered-in-error                    | entered-in-error
            corrected        | C      | entered-in-error, entered-in-error  | entered-in-error
            partial          | X      | entered-in-error                    | entered-in-error
            entered-in-error | F      | entered-in-error                    | entered-in-error
            # It comes back with the first result that counts.
            entered-in-error | F      | corrected, entered-in-error         | corrected
            entered-in-error | P      | preliminary, entered-in-error       | preliminary
            # A report should not be final before its results are.
            none             | F      | final, preliminary                  | partial!
            none             | F      | registered                          | partial!
            partial          | F      | final, preliminary                  | partial!
            none             | F      | corrected, preliminary              | corrected!
            final            | F      | final, preliminary                  | appended!
            none             | F      | final, cancelled                    | final
            none             | F      | cancelled                           | final
            # An order without final results can still be cancelled.
            none             | X      | cancelled                           | cancelled
            preliminary      | X      | preliminary                         | cancelled
            entered-in-error | X      | entered-in-error, cancelled         | cancelled
            final            | X      | cancelled                           | refused
            partial          | X      | cancelled, corrected                | refused
            """)
    void looksAtEveryResult(String before, String code, String results, String after) {
        DiagnosticReport existing = before.equals("none") ? null : existing(DiagnosticReportStatus.fromCode(before));
        ObservationStatus[] statuses = Arrays.stream(results.split(", ?"))
                .map(ObservationStatus::fromCode).toArray(ObservationStatus[]::new);

        assertThat(outcome(code, existing, true, statuses)).isEqualTo(after);
    }

    /** A report may come without results, for example when the order has just been received. */
    @Test
    void decidesWithoutResults() {
        assertThat(outcome("O", null, false)).isEqualTo("registered");
        assertThat(outcome("F", null, false)).isEqualTo("final");
        assertThat(outcome("X", null, false)).isEqualTo("cancelled");
        assertThat(outcome("X", existing(DiagnosticReportStatus.FINAL), false)).isEqualTo("refused");
    }

    @Test
    void isNotWithdrawnWhileAResultCannotBeRead() {
        assertThat(outcome("F", existing(DiagnosticReportStatus.FINAL), false, ObservationStatus.ENTEREDINERROR, null))
                .isEqualTo("corrected");
    }

    @Test
    void staysAsItIsWhenNothingIsNew() {
        for (var status : List.of(DiagnosticReportStatus.FINAL, DiagnosticReportStatus.APPENDED,
                DiagnosticReportStatus.AMENDED, DiagnosticReportStatus.CORRECTED)) {
            assertThat(outcome("F", existing(status), false, ObservationStatus.FINAL)).isEqualTo(status.toCode());
        }
    }

    @Test
    void showsThatTheTimeOfAFinalReportHasChanged() {
        DiagnosticReport earlier = existing(DiagnosticReportStatus.FINAL);
        earlier.setEffective(new DateTimeType("2026-12-19T09:00:00-05:00"));

        assertThat(outcome("F", earlier, false, ObservationStatus.FINAL)).isEqualTo("amended");
        assertThat(outcome("C", earlier, false, ObservationStatus.FINAL)).isEqualTo("corrected");
        assertThat(outcome("F", earlier.setStatus(DiagnosticReportStatus.PARTIAL), false, ObservationStatus.FINAL))
                .isEqualTo("final");
    }

    /** CareBridge repeats an attempt if it does not know whether the first one arrived. */
    @ParameterizedTest
    @MethodSource("statuses")
    void staysTheSameWhenTheSameMessageIsUsedAgain(DiagnosticReportStatus before) {
        var all = new ArrayList<>(List.of(ObservationStatus.values()));
        all.add(null);
        for (String code : CODES) {
            for (ObservationStatus one : all) {
                for (ObservationStatus other : all) {
                    DiagnosticReport existing = before == null ? null : existing(before);
                    ReportRules.Decision first = decide(code, existing, true, one, other);
                    if (first.status() == null) {
                        continue;
                    }
                    ReportRules.Decision second = decide(code, existing(first.status()), false, one, other);

                    assertThat(second.status()).as("%s with %s and %s", code, one, other).isEqualTo(first.status());
                }
            }
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"FINAL", "APPENDED", "AMENDED", "CORRECTED"})
    void neverTakesBackAFinalReport(DiagnosticReportStatus before) {
        var released = List.of(DiagnosticReportStatus.FINAL, DiagnosticReportStatus.APPENDED,
                DiagnosticReportStatus.AMENDED, DiagnosticReportStatus.CORRECTED, DiagnosticReportStatus.ENTEREDINERROR);
        for (String code : CODES) {
            for (ObservationStatus result : ObservationStatus.values()) {
                ReportRules.Decision decision = decide(code, existing(before), true, result);

                assertThat(decision.status()).as("%s with %s", code, result)
                        .satisfiesAnyOf(status -> assertThat(status).isNull(), status -> assertThat(released).contains(status));
            }
        }
    }

    @Test
    void tellsTheSenderHowToWithdrawAFinalReport() {
        ReportRules.Decision refused = decide("X", existing(DiagnosticReportStatus.FINAL), false);

        assertThat(refused.issues()).singleElement().satisfies(issue -> {
            assertThat(issue.code()).isEqualTo(Code.CONFLICTING_RESULT);
            assertThat(issue.location()).isEqualTo("OBR[1]-25");
            assertThat(issue.description()).contains("status W or D");
        });
    }

    /** One warning is enough if a result of the same order says the same. */
    @Test
    void warnsOnceAboutAMissingOriginal() {
        ReportChanges both = report("C", "OBX|1|NM|2951-2^Sodium^LN||139||||||C");

        assertThat(ReportRules.decide(both, null, List.of(ObservationStatus.CORRECTED), true).issues()).isEmpty();
    }

    static Stream<DiagnosticReportStatus> statuses() {
        return Stream.concat(Stream.of((DiagnosticReportStatus) null), Arrays.stream(DiagnosticReportStatus.values())
                .filter(status -> status != DiagnosticReportStatus.NULL));
    }

    private static String outcome(
            String code, DiagnosticReport existing, boolean newContent, ObservationStatus... results) {
        ReportRules.Decision decision = decide(code, existing, newContent, results);
        if (decision.status() == null) {
            assertThat(decision.issues()).singleElement().matches(MessageIssue::isError);
            return "refused";
        }
        assertThat(decision.issues()).hasSizeLessThan(2).noneMatch(MessageIssue::isError);
        return decision.status().toCode() + (decision.issues().isEmpty() ? "" : "!");
    }

    private static ReportRules.Decision decide(
            String code, DiagnosticReport existing, boolean newContent, ObservationStatus... results) {
        return ReportRules.decide(report(code), existing, Arrays.asList(results), newContent);
    }

    private static DiagnosticReport existing(DiagnosticReportStatus status) {
        return new DiagnosticReport().setStatus(status).setEffective(new DateTimeType("2026-12-19T09:05:00-05:00"));
    }

    private static ReportChanges report(String code, String... observations) {
        String order = "OBR|1||L1^LAB1|24326-1^Electrolytes^LN|||202612190905||||||||||||||||||" + code;
        MappedLabResults mapped = LabResultsMapper.map(LabMessages.readOrder(
                Stream.concat(Stream.of(order), Stream.of(observations)).toArray(String[]::new)), unit -> true);
        return mapped.changes().reports().getFirst();
    }
}
