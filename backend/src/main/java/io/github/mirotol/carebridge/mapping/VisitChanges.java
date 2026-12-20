package io.github.mirotol.carebridge.mapping;

import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.INVALID_VALUE;

import java.util.List;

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

/**
 * What a message changes about one visit, in FHIR terms. See {@link AdmissionChanges}.
 *
 * @param isDischarge whether the message itself reports the end of the visit, even if it does not say when that was
 */
public record VisitChanges(
        AssignedIdentifier visitNumber,
        PatientClass patientClass,
        FieldValue<Coding> admissionType,
        FieldValue<String> admittedAt,
        FieldValue<String> dischargedAt,
        boolean isDischarge) {

    /** The dates that HL7 v2 and FHIR can state are at most this long. What follows is the time. */
    private static final int LENGTH_OF_DATE = "YYYY-MM-DD".length();

    /**
     * Returns what somebody should know. If it is an error, the message contradicts what is known about the visit,
     * and the encounter must not be written.
     */
    public List<MessageIssue> applyTo(Encounter encounter, Reference patient) {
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
        switch (admittedAt) {
            case FieldValue.Absent<String>() -> { }
            case FieldValue.Deleted<String>() -> encounter.getPeriod().setStartElement(null);
            case FieldValue.Present<String>(var time) -> encounter.getPeriod().setStartElement(new DateTimeType(time));
        }
        switch (dischargedAt) {
            case FieldValue.Absent<String>() -> { }
            case FieldValue.Deleted<String>() -> encounter.getPeriod().setEndElement(null);
            case FieldValue.Present<String>(var time) -> encounter.getPeriod().setEndElement(new DateTimeType(time));
        }
        encounter.setStatus(hasEnded(encounter) ? EncounterStatus.FINISHED : patientClass.status());
        return checkPeriod(encounter.getPeriod());
    }

    /**
     * Whether the visit is over, once the times in the message have been applied. A message that says nothing about
     * the end must not reopen a visit, also if nobody knows when it ended.
     */
    private boolean hasEnded(Encounter encounter) {
        return isDischarge
                || encounter.getPeriod().hasEnd()
                || encounter.getStatus() == EncounterStatus.FINISHED && dischargedAt instanceof FieldValue.Absent;
    }

    /**
     * Looks at the two times together, because one of them may have been known before. If they cannot be compared,
     * the end is left out: FHIR requires that a period does not end before it starts.
     *
     * @see <a href="https://hl7.org/fhir/R4/datatypes.html#Period">Period, rule per-1</a>
     */
    private List<MessageIssue> checkPeriod(Period period) {
        boolean saysEnd = dischargedAt instanceof FieldValue.Present;
        boolean saysStart = admittedAt instanceof FieldValue.Present;
        if (!period.hasStart() || !period.hasEnd() || !saysEnd && !saysStart) {
            return List.of();
        }
        String location = saysEnd ? "PV1-45" : "PV1-44";
        if (isCertainlyBefore(period.getEndElement(), period.getStartElement())) {
            return List.of(MessageIssue.error(INVALID_VALUE, location,
                    "The visit would end before it starts. At least one of the admission time and the discharge time "
                            + "is wrong. One of them may come from an earlier message"));
        }
        if (!isValidOrder(period.getStartElement(), period.getEndElement())) {
            period.setEndElement(null);
            return List.of(MessageIssue.warning(INVALID_VALUE, location,
                    "The visit has ended, but the discharge time was left out. The admission time and the discharge "
                            + "time are not equally precise, and FHIR cannot compare them if they are so close"));
        }
        return List.of();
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
