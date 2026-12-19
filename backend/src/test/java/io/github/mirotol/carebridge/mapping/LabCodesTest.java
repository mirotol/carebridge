package io.github.mirotol.carebridge.mapping;

import static org.assertj.core.api.Assertions.assertThat;

import org.hl7.fhir.r4.model.DiagnosticReport.DiagnosticReportStatus;
import org.hl7.fhir.r4.model.Observation.ObservationStatus;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class LabCodesTest {

    @ParameterizedTest
    @CsvSource({
            "F, FINAL",
            "P, PRELIMINARY",
            "C, CORRECTED",
            "D, ENTEREDINERROR",
            "W, ENTEREDINERROR",
            "X, CANCELLED",
            // Our own choice, because the official map has nothing for them.
            "I, REGISTERED",
            "R, PRELIMINARY",
            "S, PRELIMINARY"})
    void mapsTheStatusOfAResult(String code, ObservationStatus expected) {
        assertThat(ResultStatusCodes.toStatus(code)).contains(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"N", "O", "U", "A", "B", "V", "f", "Final", ""})
    void doesNotGuessTheStatusOfAResult(String code) {
        assertThat(ResultStatusCodes.toStatus(code)).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
            "O, REGISTERED",
            "I, REGISTERED",
            "S, REGISTERED",
            "R, PARTIAL",
            "P, PRELIMINARY",
            "F, FINAL",
            "C, CORRECTED",
            "X, CANCELLED",
            // Our own choice, because the official map has nothing for it.
            "A, PARTIAL"})
    void mapsTheStatusOfAReport(String code, DiagnosticReportStatus expected) {
        assertThat(ReportStatusCodes.toStatus(code)).contains(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Y", "Z", "f", "Final", ""})
    void doesNotGuessTheStatusOfAReport(String code) {
        assertThat(ReportStatusCodes.toStatus(code)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"h", "High", "null", "QCF", "TOX", ""})
    void doesNotGuessAFlag(String code) {
        assertThat(AbnormalFlagCodes.toCoding(code)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ch", "Chemistry", ""})
    void doesNotGuessAServiceSection(String code) {
        assertThat(ServiceSectionCodes.toCoding(code)).isEmpty();
    }
}
