package io.github.mirotol.carebridge.mapping;

import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.CONFLICTING_STATUS;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.INVALID_VALUE;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.hl7.fhir.r4.model.BaseDateTimeType;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Encounter.EncounterStatus;
import org.hl7.fhir.r4.model.Period;
import org.hl7.fhir.r4.model.Reference;

import ca.uhn.fhir.model.api.TemporalPrecisionEnum;
import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.hl7.FieldValue;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageType;

/**
 * What a message changes about one visit, in FHIR terms. See {@link AdmissionChanges}. Some of it can be outdated
 * without the rest: see {@link AdmissionPart}.
 *
 * @param dischargedAt  the end of the visit, from PV1-45, or from EVN-6 in a discharge without PV1-45. A
 *                      cancelled discharge or admission always removes it
 * @param dischargeField the field that {@code dischargedAt} comes from, for what is said about it
 * @param type          the event. A discharge ends the visit even if it does not say when that was, and only an
 *                      admission and its cancellation say whether the visit takes place
 */
public record VisitChanges(
        AssignedIdentifier visitNumber,
        PatientClass patientClass,
        FieldValue<Coding> admissionType,
        FieldValue<String> admittedAt,
        FieldValue<String> dischargedAt,
        String dischargeField,
        MessageType type) {

    private static final MessageIssue DISCHARGE_OF_CANCELLED_VISIT = MessageIssue.error(CONFLICTING_STATUS, "PV1",
            "The admission for this visit has been cancelled, and a visit that did not take place cannot end. One of "
                    + "the two messages is wrong. If it was the cancellation, a new admission has to come first");
    private static final MessageIssue CANCELLATION_OF_ENDED_VISIT = MessageIssue.error(CONFLICTING_STATUS, "PV1",
            "A newer message has already discharged the patient from this visit, and a visit that ended did take "
                    + "place. One of the two messages is wrong");
    private static final MessageIssue END_OF_CANCELLED_VISIT = MessageIssue.warning(CONFLICTING_STATUS, "PV1-45",
            "The admission for this visit has been cancelled, so the discharge time was not used. If the visit took "
                    + "place after all, the discharge has to be sent again after a new admission");
    private static final MessageIssue REMOVED_NEWER_END = MessageIssue.warning(CONFLICTING_STATUS, "PV1-45",
            "A newer update had a discharge time for this visit. It was removed, because this message cancels the "
                    + "admission. If the visit took place after all, the discharge has to be sent again after a new "
                    + "admission");

    /** The dates that HL7 v2 and FHIR can state are at most this long. What follows is the time. */
    private static final int LENGTH_OF_DATE = "YYYY-MM-DD".length();

    /** Whether the message says anything about the end. If it does not, it cannot overtake one that does. */
    public boolean saysEnd() {
        return isDischarge() || !(dischargedAt instanceof FieldValue.Absent);
    }

    /** Whether the message says that the visit takes place, or that it does not. */
    public boolean saysWhetherItTakesPlace() {
        return type == MessageType.ADMISSION || cancelsAdmission();
    }

    private boolean isDischarge() {
        return type == MessageType.DISCHARGE;
    }

    private boolean cancelsAdmission() {
        return type == MessageType.ADMISSION_CANCELLED;
    }

    /** Applies every part. */
    public List<MessageIssue> applyTo(Encounter encounter, Reference patient) {
        return applyTo(encounter, patient, EnumSet.allOf(AdmissionPart.class));
    }

    /**
     * Returns what somebody should know. If it is an error, the message contradicts what is known about the visit,
     * and the encounter must not be written. If the message changes anything, a type that is still missing is then
     * marked as unknown. Nobody is warned about that, because many senders never fill PV1-4.
     *
     * @param parts what is not outdated. The visit itself is its number, patient, class, type and start
     */
    public List<MessageIssue> applyTo(Encounter encounter, Reference patient, Set<AdmissionPart> parts) {
        Encounter before = encounter.copy();
        List<MessageIssue> issues = applyParts(encounter, patient, parts);
        if (!encounter.equalsDeep(before)) {
            MissingValues.fillIn(encounter);
        }
        return issues;
    }

    private List<MessageIssue> applyParts(Encounter encounter, Reference patient, Set<AdmissionPart> parts) {
        EncounterStatus known = encounter.getStatus();
        boolean visit = parts.contains(AdmissionPart.VISIT);
        boolean saysWhetherItTakesPlace = parts.contains(AdmissionPart.TAKES_PLACE) && saysWhetherItTakesPlace();
        boolean cancels = saysWhetherItTakesPlace && cancelsAdmission();
        if (isDischarge() && parts.contains(AdmissionPart.DISCHARGE) && known == EncounterStatus.CANCELLED) {
            return List.of(DISCHARGE_OF_CANCELLED_VISIT);
        }
        // The other way round. An update can end a visit too, but it does not contradict the cancellation.
        if (cancels && !parts.contains(AdmissionPart.DISCHARGE) && known == EncounterStatus.FINISHED) {
            return List.of(CANCELLATION_OF_ENDED_VISIT);
        }
        boolean endStated = parts.contains(AdmissionPart.END) && saysEnd();
        if (!visit && !endStated && !saysWhetherItTakesPlace) {
            return List.of();
        }
        // Only a newer admission brings a cancelled visit back.
        boolean cancelled = cancels || !saysWhetherItTakesPlace && known == EncounterStatus.CANCELLED;
        Period period = encounter.getPeriod();
        // The getters of the library add an empty element, which would count as a change.
        DateTimeType knownStart = period.hasStart() ? period.getStartElement().copy() : null;
        if (visit) {
            applyVisit(encounter, patient);
        }
        boolean endUsed = endStated && !cancelled;
        if (endUsed) {
            apply(dischargedAt, period.hasEnd() ? period.getEndElement() : null, period::setEndElement);
        }
        // Also an end from a newer update: what did not take place has no end.
        boolean removesNewerEnd = cancels && period.hasEnd() && !parts.contains(AdmissionPart.END);
        if (cancels) {
            period.setEndElement(null);
        }
        encounter.setStatus(cancelled ? EncounterStatus.CANCELLED : status(encounter, known, visit, endUsed));
        List<MessageIssue> issues = checkPeriod(period, knownStart,
                visit && admittedAt instanceof FieldValue.Present,
                endUsed && dischargedAt instanceof FieldValue.Present);
        if (removesNewerEnd) {
            return List.of(REMOVED_NEWER_END);
        }
        boolean endIgnored = endStated && cancelled && dischargedAt instanceof FieldValue.Present;
        return endIgnored ? Stream.concat(Stream.of(END_OF_CANCELLED_VISIT), issues.stream()).toList() : issues;
    }

    private void applyVisit(Encounter encounter, Reference patient) {
        if (encounter.getIdentifier().stream().noneMatch(known -> Identifiers.isSame(known, visitNumber))) {
            encounter.addIdentifier(Identifiers.toIdentifier(visitNumber, "VN", "Visit number"));
        }
        encounter.setSubject(patient);
        encounter.setClass_(patientClass.encounterClass().copy());
        switch (admissionType) {
            case FieldValue.Absent<Coding>() -> { }
            case FieldValue.Deleted<Coding>() -> encounter.setType(null);
            case FieldValue.Present<Coding>(var coding) -> {
                encounter.setType(null);
                encounter.addType(new CodeableConcept(coding.copy()));
            }
        }
        Period period = encounter.getPeriod();
        apply(admittedAt, period.hasStart() ? period.getStartElement() : null, period::setStartElement);
    }

    /**
     * A less precise time that agrees with the known one does not replace it, as for birth dates: 2026-12-19 must
     * not replace 2026-12-19T08:15. It says less, and FHIR could then no longer compare start and end.
     *
     * @param known the time on the server, or null
     */
    private static void apply(FieldValue<String> field, DateTimeType known, Consumer<DateTimeType> set) {
        switch (field) {
            case FieldValue.Absent<String>() -> { }
            case FieldValue.Deleted<String>() -> set.accept(null);
            case FieldValue.Present<String>(var time) -> {
                var stated = new DateTimeType(time);
                boolean saysLess = known != null && stated.getPrecision().ordinal() < known.getPrecision().ordinal()
                        && known.getValueAsString().startsWith(time);
                if (!saysLess) {
                    set.accept(stated);
                }
            }
        }
    }

    /**
     * The status of a visit that takes place. Whether it is over decides. A message that says nothing about the end
     * must not reopen a visit, also if nobody knows when it ended. Until the end, the patient class decides.
     *
     * @param known the status before this message
     */
    private EncounterStatus status(Encounter encounter, EncounterStatus known, boolean visit, boolean endStated) {
        boolean ended = encounter.getPeriod().hasEnd()
                || (endStated ? isDischarge() : known == EncounterStatus.FINISHED);
        if (ended) {
            return EncounterStatus.FINISHED;
        }
        if (visit) {
            return patientClass.status();
        }
        if (known != null && known != EncounterStatus.FINISHED && known != EncounterStatus.CANCELLED) {
            return known;
        }
        // This message reopened the visit or brought it back, but its class is outdated. The known one counts.
        return PatientClassCodes.of(encounter.getClass_()).orElse(patientClass).status();
    }

    /**
     * Looks at the two times together, because one of them may have been known before. If they cannot be compared,
     * what this message brought is left out: FHIR requires that a period does not end before it starts.
     *
     * @param knownStart the start before this message, or null
     * @see <a href="https://hl7.org/fhir/R4/datatypes.html#Period">Period, rule per-1</a>
     */
    private List<MessageIssue> checkPeriod(
            Period period, DateTimeType knownStart, boolean saysStart, boolean saysEnd) {
        if (!period.hasStart() || !period.hasEnd() || !saysEnd && !saysStart) {
            return List.of();
        }
        String location = saysEnd ? dischargeField : "PV1-44";
        if (isCertainlyBefore(period.getEndElement(), period.getStartElement())) {
            return List.of(MessageIssue.error(INVALID_VALUE, location,
                    "The visit would end before it starts. At least one of the admission time and the discharge time "
                            + "is wrong. One of them may come from an earlier message"));
        }
        if (isValidOrder(period.getStartElement(), period.getEndElement())) {
            return List.of();
        }
        if (saysEnd) {
            period.setEndElement(null);
            return List.of(MessageIssue.warning(INVALID_VALUE, location,
                    "The visit has ended, but the discharge time was left out. The admission time and the discharge "
                            + "time are not equally precise, and FHIR cannot compare them if they are so close"));
        }
        // A known end stays. It may be the only record of the discharge.
        period.setStartElement(knownStart);
        return List.of(MessageIssue.warning(INVALID_VALUE, location,
                "The admission time was left out. It is not as precise as the known discharge time, and FHIR cannot "
                        + "compare them if they are so close"));
    }

    /** Goes by the calendar of the hospital if one of the two has no time of day. */
    private static boolean isCertainlyBefore(DateTimeType one, DateTimeType other) {
        if (hasTimeOfDay(one) && hasTimeOfDay(other)) {
            return one.getValue().before(other.getValue());
        }
        String first = one.getValueAsString();
        String second = other.getValueAsString();
        int length = Math.min(LENGTH_OF_DATE, Math.min(first.length(), second.length()));
        return first.substring(0, length).compareTo(second.substring(0, length)) < 0;
    }

    /**
     * Whether the validator will accept the two as a period. It moves times to UTC, but not dates, and refuses what
     * it cannot compare. So a start at 08:15 and an end on the same day, without a time, are refused.
     */
    private static boolean isValidOrder(DateTimeType start, DateTimeType end) {
        Integer order = BaseDateTimeType.compareTimes(inUtc(start), inUtc(end), null);
        return order != null && order <= 0;
    }

    private static DateTimeType inUtc(DateTimeType time) {
        DateTimeType copy = time.copy();
        if (hasTimeOfDay(copy)) {
            copy.setTimeZoneZulu(true);
        }
        return copy;
    }

    private static boolean hasTimeOfDay(DateTimeType time) {
        return time.getPrecision().ordinal() > TemporalPrecisionEnum.DAY.ordinal();
    }
}
