package io.github.mirotol.carebridge.mapping;

import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.CONFLICTING_RESULT;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.CONFLICTING_STATUS;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNKNOWN_RESULT;

import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Observation.ObservationStatus;

import io.github.mirotol.carebridge.messaging.MessageIssue;

/**
 * What a message may do to a result that exists. Somebody may have treated the patient because of a final
 * result, so only a correction may change it, and everybody can see that it was corrected.
 *
 * <p>HL7 v2.5.1 says of the status F: "Can only be changed with a corrected result". The complete rules are
 * in docs/mappings/oru-r01.md.
 *
 * @see <a href="https://www.hl7.eu/HL7v2x/v251/std251/ch07.html">HL7 v2.5.1, section 7.4.2.11 and table 0085</a>
 */
public final class ResultRules {

    /**
     * What to do with one result.
     *
     * @param status the status that the result gets, or null if it stays as it is. If there is none yet, none
     *               is created then
     * @param issue  what somebody should know, or null. If it is an error, the message must not be used
     */
    public record Decision(ObservationStatus status, MessageIssue issue) {

        public boolean isRefused() {
            return issue != null && issue.isError();
        }
    }

    private ResultRules() {
    }

    /** @param existing null if the result is not on the server */
    public static Decision decide(ObservationChanges change, Observation existing) {
        ObservationStatus before = existing == null ? null : existing.getStatus();
        boolean withdrawn = before == ObservationStatus.ENTEREDINERROR;
        boolean released = existing != null && !withdrawn && !canStillChange(before);
        Decision decision = switch (change.status()) {
            case FINAL -> released ? repeat(change, existing)
                    // It replaces a result that somebody may have seen, so "final" would hide something.
                    : become(withdrawn ? ObservationStatus.CORRECTED : ObservationStatus.FINAL);
            case CORRECTED -> released || withdrawn ? become(ObservationStatus.CORRECTED)
                    : new Decision(ObservationStatus.CORRECTED, MessageIssue.warning(
                            UNKNOWN_RESULT, change.location() + "-11", "CareBridge never had the final result that "
                                    + "this corrects, so it may be missing in other places too. "
                                    + "The correction was used"));
            case PRELIMINARY -> released ? refuseToTakeBack(change) : become(ObservationStatus.PRELIMINARY);
            case REGISTERED, CANCELLED -> {
                if (released) {
                    yield refuseToTakeBack(change);
                }
                if (withdrawn) {
                    // Any other status would hide that the result was wrong, and there is nothing to replace it.
                    yield new Decision(null, MessageIssue.warning(CONFLICTING_STATUS, change.location() + "-11",
                            "This result was withdrawn and the message has no replacement, so it stays withdrawn"));
                }
                yield before == ObservationStatus.PRELIMINARY && change.status() == ObservationStatus.REGISTERED
                        ? refuse(change.location() + "-11", "There is a preliminary result already, so it cannot be "
                                + "pending again. Send the status P or F with a result, or X if there will be none")
                        : become(change.status());
            }
            case ENTEREDINERROR -> existing != null ? become(ObservationStatus.ENTEREDINERROR)
                    : new Decision(null, MessageIssue.warning(UNKNOWN_RESULT, change.location() + "-11",
                            "CareBridge does not have the result that this withdraws, so nothing was changed"));
            // ResultStatusCodes gives no other.
            default -> throw new IllegalArgumentException("Unexpected status " + change.status());
        };
        // A withdrawn result no longer counts, so it may be replaced by anything.
        return !withdrawn && existing != null && writesContent(decision) && change.wouldLoseTheValueOf(existing)
                ? refuse(change.location() + "-5", "The message has only an abnormal flag for a result that "
                        + "has a value. Send the value too, or \"\" if it must be removed")
                : decision;
    }

    private static boolean writesContent(Decision decision) {
        return switch (decision.status()) {
            case null -> false;
            case ENTEREDINERROR, CANCELLED -> false;
            default -> true;
        };
    }

    /** Whether the laboratory has released the result as final, perhaps with a correction since then. */
    static boolean isFinal(ObservationStatus status) {
        return switch (status) {
            case FINAL, AMENDED, CORRECTED -> true;
            case null, default -> false;
        };
    }

    /**
     * Whether the laboratory had not released the result yet. A status that CareBridge does not use comes from
     * somebody else. Such a result may have been released, so it is protected too.
     */
    private static boolean canStillChange(ObservationStatus status) {
        return switch (status) {
            case REGISTERED, PRELIMINARY, CANCELLED -> true;
            case null, default -> false;
        };
    }

    /** The same result may come again, for example because another one was added to the order. */
    private static Decision repeat(ObservationChanges change, Observation existing) {
        if (!change.hasSameContentAs(existing)) {
            return refuse(change.location() + "-11", "This result is final already, with another value, abnormal flag, "
                    + "reference range or time. To correct it, send it with the status C");
        }
        return become(isFinal(existing.getStatus()) ? existing.getStatus() : ObservationStatus.FINAL);
    }

    private static Decision refuseToTakeBack(ObservationChanges change) {
        return refuse(change.location() + "-11", "This result is final already, and this status would take it back. "
                + "To correct it, send it with the status C. To withdraw it, use the status W or D");
    }

    private static Decision become(ObservationStatus status) {
        return new Decision(status, null);
    }

    private static Decision refuse(String location, String description) {
        return new Decision(null, MessageIssue.error(CONFLICTING_RESULT, location, description));
    }
}
