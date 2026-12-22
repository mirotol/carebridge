package io.github.mirotol.carebridge.mapping;

import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.INVALID_VALUE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.MISSING_VALUE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNKNOWN_CODE;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.Observation.ObservationStatus;
import org.hl7.fhir.r4.model.Period;
import org.hl7.fhir.r4.model.Type;

import io.github.mirotol.carebridge.hl7.FieldValue;
import io.github.mirotol.carebridge.hl7.FieldValue.Absent;
import io.github.mirotol.carebridge.hl7.FieldValue.Deleted;
import io.github.mirotol.carebridge.hl7.FieldValue.Present;
import io.github.mirotol.carebridge.hl7.LabOrder;
import io.github.mirotol.carebridge.hl7.LabResult;
import io.github.mirotol.carebridge.hl7.LabResults;
import io.github.mirotol.carebridge.hl7.ObservationValue;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/**
 * Maps lab results to FHIR. Somebody may treat a patient because of a result, so one that cannot be
 * translated exactly stops the whole message. Only what surrounds it, such as an unknown abnormal flag,
 * may be left out with a warning.
 */
public final class LabResultsMapper {

    private static final Coding LABORATORY = new Coding(
            "http://terminology.hl7.org/CodeSystem/observation-category", "laboratory", "Laboratory");

    private final Predicate<String> isUcum;
    private final ZoneId timeZone;
    private final List<MessageIssue> issues;

    private LabResultsMapper(Predicate<String> isUcum, ZoneId timeZone, List<MessageIssue> issues) {
        this.isUcum = isUcum;
        this.timeZone = timeZone;
        this.issues = issues;
    }

    /** @param isUcum whether a text is a valid UCUM unit. Passed in, because it takes a file of definitions */
    public static MappedLabResults map(LabResults results, Predicate<String> isUcum) {
        var issues = new ArrayList<>(results.warnings());
        var mapper = new LabResultsMapper(isUcum, results.timeZone(), issues);
        var changes = new LabResultsChanges(
                results.medicalRecordNumber(),
                BirthDates.toDate(results.birthDate(), issues),
                results.visitNumber(),
                results.orders().stream().map(mapper::report).toList());
        return new MappedLabResults(issues.stream().anyMatch(MessageIssue::isError) ? null : changes, issues);
    }

    private ReportChanges report(LabOrder order) {
        String location = order.location();
        var status = ReportStatusCodes.toStatus(order.status()).orElse(null);
        if (status == null) {
            issues.add(MessageIssue.error(UNKNOWN_CODE, location + "-25",
                    "The status of the results is not one that CareBridge can use from HL7 table 0123"));
        }
        Coding section = section(order);
        FieldValue<Type> effective = effective(order);
        return new ReportChanges(
                location,
                order.fillerOrderNumber(),
                order.status(),
                status,
                Concepts.toConcept(order.service(), location + "-4", issues),
                section,
                effective,
                DateTimes.toInstant(order.reportedAt(), timeZone, location + "-22", "time of the report", issues),
                order.results().stream()
                        .map(result -> observation(
                                result, section == null || ServiceSectionCodes.isLaboratory(section), effective))
                        .toList());
    }

    /** The category of a result that comes from a laboratory. */
    public static Coding laboratory() {
        return LABORATORY.copy();
    }

    private Coding section(LabOrder order) {
        if (!(order.serviceSection() instanceof Present<String>(var code))) {
            return null;
        }
        return ServiceSectionCodes.toCoding(code).orElseGet(() -> {
            issues.add(MessageIssue.warning(UNKNOWN_CODE, order.location() + "-24",
                    "The diagnostic service section is not in HL7 table 0074, so it was left out"));
            return null;
        });
    }

    /** A moment, or a period if the message also says when it ended. */
    private FieldValue<Type> effective(LabOrder order) {
        FieldValue<String> start = DateTimes.toDateTime(
                order.observedFrom(), timeZone, order.location() + "-7", "observation time", issues);
        FieldValue<String> end = DateTimes.toDateTime(
                order.observedUntil(), timeZone, order.location() + "-8", "observation end time", issues);
        if (!(end instanceof Present<String>(var until))) {
            return dateTime(start);
        }
        var period = new Period().setEndElement(new DateTimeType(until));
        if (start instanceof Present<String>(var from)) {
            if (!isInOrder(from, until)) {
                issues.add(MessageIssue.error(INVALID_VALUE, order.location() + "-8", "The observation end time "
                        + "is before the start, or one of them is less precise, so that nobody can tell"));
            }
            period.setStartElement(new DateTimeType(from));
        }
        return new Present<>(period);
    }

    /** FHIR does not allow a period that ends before it starts. Both are in FHIR notation. */
    private static boolean isInOrder(String from, String until) {
        boolean hasTime = from.contains("T");
        if (hasTime && until.contains("T")) {
            return !OffsetDateTime.parse(from).isAfter(OffsetDateTime.parse(until));
        }
        return !hasTime && from.length() == until.length() && from.compareTo(until) <= 0;
    }

    private static FieldValue<Type> dateTime(FieldValue<String> time) {
        return switch (time) {
            case Absent<String>() -> new Absent<>();
            case Deleted<String>() -> new Deleted<>();
            case Present<String>(var text) -> new Present<>(new DateTimeType(text));
        };
    }

    /** @param reportTime the time of the order, which applies to every result without a time of its own */
    private ObservationChanges observation(LabResult result, boolean laboratory, FieldValue<Type> reportTime) {
        String location = result.location();
        var status = ResultStatusCodes.toStatus(result.status()).orElse(null);
        if (status == null) {
            issues.add(MessageIssue.error(UNKNOWN_CODE, location + "-11",
                    "The status of the result is not one that CareBridge can use from HL7 table 0085"));
        }
        CodeableConcept test = Concepts.toConcept(result.test(), location + "-3", issues);
        FieldValue<Type> value = value(result);
        List<Coding> interpretation = interpretation(result);
        FieldValue<String> observedAt = DateTimes.toDateTime(
                result.observedAt(), timeZone, location + "-14", "observation time", issues);
        var changes = new ObservationChanges(location, result.identifier(), result.status(), status, test,
                laboratory ? laboratory() : null, value, interpretation, result.referenceRange(),
                observedAt instanceof Present ? dateTime(observedAt) : reportTime);
        if (status != null && needsOutcome(status)) {
            // A value that is there but not usable is already an issue.
            if (!changes.hasOutcome() && !(result.value() instanceof Present)) {
                issues.add(MessageIssue.error(MISSING_VALUE, location + "-5", "There is neither a value nor a known "
                        + "abnormal flag, although the status says that there is a result"));
            }
            if (result.observedAt() instanceof Absent && changes.effective() instanceof Absent) {
                issues.add(MessageIssue.warning(MISSING_VALUE, location + "-14",
                        "Neither the result nor its order says when the observation was made"));
            }
        }
        if (status == ObservationStatus.CANCELLED && changes.hasOutcome()) {
            issues.add(MessageIssue.warning(INVALID_VALUE, location + "-5", "The status says that there will be no "
                    + "result, so the value and the abnormal flags were left out"));
        }
        return changes;
    }

    private static boolean needsOutcome(ObservationStatus status) {
        return switch (status) {
            case FINAL, PRELIMINARY, CORRECTED -> true;
            // Not known yet, never going to be known, or withdrawn.
            default -> false;
        };
    }

    private FieldValue<Type> value(LabResult result) {
        return switch (result.value()) {
            case Absent<ObservationValue>() -> new Absent<>();
            case Deleted<ObservationValue>() -> new Deleted<>();
            case Present<ObservationValue>(var value) -> {
                Type type = new ResultValues(result.unit(), isUcum, result.location(), issues).toValue(value);
                yield type == null ? new Absent<>() : new Present<>(type);
            }
        };
    }

    private List<Coding> interpretation(LabResult result) {
        var known = new ArrayList<Coding>();
        for (String flag : result.abnormalFlags()) {
            AbnormalFlagCodes.toCoding(flag).ifPresentOrElse(known::add,
                    () -> issues.add(MessageIssue.warning(UNKNOWN_CODE, result.location() + "-8",
                            "An abnormal flag is not in HL7 table 0078, so it was left out")));
        }
        return known;
    }
}
