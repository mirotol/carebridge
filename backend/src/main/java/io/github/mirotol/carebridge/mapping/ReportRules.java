package io.github.mirotol.carebridge.mapping;

import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.CONFLICTING_RESULT;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.CONFLICTING_STATUS;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNKNOWN_RESULT;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.DiagnosticReport.DiagnosticReportStatus;
import org.hl7.fhir.r4.model.Observation.ObservationStatus;

import io.github.mirotol.carebridge.messaging.MessageIssue;

/**
 * Which status a report gets. It follows from OBR-25, from what the report was before and from all of its
 * results, because the report must not say less than they do: a final report stays final, and one with a
 * corrected result says so. The complete rules are in docs/mappings/oru-r01.md.
 *
 * @see <a href="https://hl7.org/fhir/R4/diagnosticreport.html">FHIR, section "Diagnostic Report Status"</a>
 * @see <a href="https://hl7.org/fhir/R4/valueset-diagnostic-report-status.html">FHIR definitions</a>
 */
public final class ReportRules {

    /**
     * @param status null if the message must not be used
     * @param issues what somebody should know. If one is an error, the message must not be used
     */
    public record Decision(DiagnosticReportStatus status, List<MessageIssue> issues) {

        public Decision {
            issues = List.copyOf(issues);
        }
    }

    private ReportRules() {
    }

    /**
     * @param existing   null if the report is not on the server
     * @param results    the status of every result of the report as it will be, also of those that the message does
     *                   not mention. Null for one that cannot be read
     * @param newContent whether the message adds a result to the report, or changes one
     */
    public static Decision decide(ReportChanges change, DiagnosticReport existing,
            Collection<ObservationStatus> results, boolean newContent) {
        DiagnosticReportStatus stated = change.status();
        DiagnosticReportStatus before = existing == null ? null : existing.getStatus();
        boolean released = isReleased(before);
        String location = change.location() + "-25";

        if (!results.isEmpty() && results.stream().allMatch(ObservationStatus.ENTEREDINERROR::equals)) {
            return new Decision(DiagnosticReportStatus.ENTEREDINERROR, List.of());
        }
        if (stated == DiagnosticReportStatus.CANCELLED) {
            return released || results.stream().anyMatch(ResultRules::isFinal)
                    ? new Decision(null, List.of(MessageIssue.error(CONFLICTING_RESULT, location,
                            "The order has final results, so it cannot be cancelled. To withdraw them, send each of "
                                    + "them with the status W or D")))
                    : new Decision(stated, List.of());
        }
        boolean statedFinal = stated == DiagnosticReportStatus.FINAL || stated == DiagnosticReportStatus.CORRECTED;
        if (!statedFinal && !released) {
            return isStarted(before) && stated == DiagnosticReportStatus.REGISTERED
                    ? new Decision(before, List.of(notTakenBack(location)))
                    : new Decision(stated, List.of());
        }

        DiagnosticReportStatus status = releasedStatus(change, existing, results, newContent);
        if (!statedFinal) {
            return new Decision(status, List.of(notTakenBack(location)));
        }
        var issues = new ArrayList<MessageIssue>();
        if (results.stream().anyMatch(ReportRules::isPending)) {
            issues.add(MessageIssue.warning(CONFLICTING_STATUS, location,
                    "The message calls the report final, but at least one of its results is not final yet"));
        }
        // If a result is a correction too, there is already a warning about that one.
        if (existing == null && stated == DiagnosticReportStatus.CORRECTED
                && change.observations().stream().noneMatch(result -> result.status() == ObservationStatus.CORRECTED)) {
            issues.add(MessageIssue.warning(UNKNOWN_RESULT, location, "CareBridge never had the report that this "
                    + "corrects, so it may be missing in other places too. The correction was used"));
        }
        return new Decision(status, issues);
    }

    /** The status of a report that is or was final, or that the message calls final. */
    private static DiagnosticReportStatus releasedStatus(ReportChanges change, DiagnosticReport existing,
            Collection<ObservationStatus> results, boolean newContent) {
        DiagnosticReportStatus before = existing == null ? null : existing.getStatus();
        boolean corrected = change.status() == DiagnosticReportStatus.CORRECTED
                || before == DiagnosticReportStatus.CORRECTED
                // It was withdrawn, and now it has a result again.
                || before == DiagnosticReportStatus.ENTEREDINERROR
                || results.contains(ObservationStatus.CORRECTED)
                || results.contains(ObservationStatus.ENTEREDINERROR);
        if (corrected) {
            return DiagnosticReportStatus.CORRECTED;
        }
        if (!isReleased(before)) {
            // FHIR: a report should not be final until all the results reported with it are.
            return results.stream().anyMatch(ReportRules::isPending)
                    ? DiagnosticReportStatus.PARTIAL : DiagnosticReportStatus.FINAL;
        }
        if (change.changesTheTimeOf(existing)) {
            return DiagnosticReportStatus.AMENDED;
        }
        return before == DiagnosticReportStatus.FINAL && newContent ? DiagnosticReportStatus.APPENDED : before;
    }

    private static MessageIssue notTakenBack(String location) {
        return MessageIssue.warning(CONFLICTING_STATUS, location,
                "The report has got further than this status says, so its status was not taken back");
    }

    /** Whether the report has been final, perhaps with changes since then. */
    private static boolean isReleased(DiagnosticReportStatus status) {
        return switch (status) {
            case FINAL, AMENDED, CORRECTED, APPENDED -> true;
            case null, default -> false;
        };
    }

    private static boolean isStarted(DiagnosticReportStatus status) {
        return status == DiagnosticReportStatus.PARTIAL || status == DiagnosticReportStatus.PRELIMINARY;
    }

    private static boolean isPending(ObservationStatus status) {
        return status == ObservationStatus.REGISTERED || status == ObservationStatus.PRELIMINARY;
    }
}
