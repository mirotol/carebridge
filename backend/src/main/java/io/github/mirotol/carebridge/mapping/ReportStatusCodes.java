package io.github.mirotol.carebridge.mapping;

import java.util.Optional;

import org.hl7.fhir.r4.model.DiagnosticReport.DiagnosticReportStatus;

/**
 * OBR-25 status of an order's results (HL7 table 0123) to {@code DiagnosticReport.status}.
 *
 * <p>The official map leaves out {@code A} (some results available). It is used here anyway, because the
 * FHIR definition of {@code partial} fits.
 *
 * @see <a href="https://hl7.org/fhir/uv/v2mappings/ConceptMap-table-hl70123-queries-to-diagnostic-report-status.html">official map</a>
 * @see <a href="https://hl7.org/fhir/R4/codesystem-diagnostic-report-status.html">FHIR definitions</a>
 */
final class ReportStatusCodes {

    private ReportStatusCodes() {
    }

    /** Returns nothing for a code outside the table, and for Y and Z, which only answer a query. */
    static Optional<DiagnosticReportStatus> toStatus(String code) {
        return switch (code) {
            case "O", "I", "S" -> Optional.of(DiagnosticReportStatus.REGISTERED);
            case "A", "R" -> Optional.of(DiagnosticReportStatus.PARTIAL);
            case "P" -> Optional.of(DiagnosticReportStatus.PRELIMINARY);
            case "F" -> Optional.of(DiagnosticReportStatus.FINAL);
            case "C" -> Optional.of(DiagnosticReportStatus.CORRECTED);
            case "X" -> Optional.of(DiagnosticReportStatus.CANCELLED);
            default -> Optional.empty();
        };
    }
}
