package io.github.mirotol.carebridge.mapping;

import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.AMBIGUOUS_TIME;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.INVALID_VALUE;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import org.hl7.fhir.r4.model.Base;
import org.hl7.fhir.r4.model.BaseDateTimeType;
import org.hl7.fhir.r4.model.Period;
import org.hl7.fhir.r4.model.Type;

import io.github.mirotol.carebridge.hl7.FieldValue;
import io.github.mirotol.carebridge.mapping.Hl7Time.InvalidTimeException;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/** Translates fields with a date and time, and explains what is wrong with those that are not usable. */
final class DateTimes {

    private DateTimes() {
    }

    /**
     * @param zone     the source's own zone, for a time that does not state an offset
     * @param location the field, such as "PV1-44"
     * @param name     what the field is called in a sentence, such as "admission time"
     */
    static FieldValue<String> toDateTime(
            FieldValue<String> field, ZoneId zone, String location, String name, List<MessageIssue> issues) {
        if (!(field instanceof FieldValue.Present<String>(var text))) {
            return field;
        }
        try {
            var time = Hl7Time.toDateTime(text, zone);
            switch (time.note()) {
                case NONE -> { }
                case HAPPENED_TWICE -> issues.add(MessageIssue.warning(AMBIGUOUS_TIME, location,
                        "The clocks went back, so this local time happened twice. The first was used"));
                case HOUR_DROPPED -> issues.add(MessageIssue.warning(INVALID_VALUE, location,
                        "The " + name + " has an hour but no minutes, so only the day was kept"));
            }
            return new FieldValue.Present<>(time.value());
        } catch (InvalidTimeException e) {
            issues.add(MessageIssue.error(INVALID_VALUE, location,
                    "The " + name + " is not a valid HL7 time, or the clocks skipped it"));
            return new FieldValue.Absent<>();
        }
    }

    /**
     * Like {@link #toDateTime}, for a FHIR {@code instant}, which must be known to the second. A less precise
     * time is left out with a warning, because adding zeros would claim something that nobody said.
     *
     * @see <a href="https://hl7.org/fhir/R4/datatypes.html#instant">instant</a>
     */
    static FieldValue<String> toInstant(
            FieldValue<String> field, ZoneId zone, String location, String name, List<MessageIssue> issues) {
        var found = new ArrayList<MessageIssue>();
        FieldValue<String> time = toDateTime(field, zone, location, name, found);
        if (time instanceof FieldValue.Present
                && field instanceof FieldValue.Present<String>(var text) && !Hl7Time.isPreciseToTheSecond(text)) {
            issues.add(MessageIssue.warning(INVALID_VALUE, location,
                    "The " + name + " is not precise to the second, so it was left out"));
            return new FieldValue.Absent<>();
        }
        issues.addAll(found);
        return time;
    }

    /**
     * Whether two times of an observation are the same moment, or the same period, and equally precise.
     * The comparison in the library ignores the precision, and takes a day for midnight.
     */
    static boolean isSame(Type one, Type other) {
        if (one instanceof Period first && other instanceof Period second) {
            return isSame(first.getStartElement(), second.getStartElement())
                    && isSame(first.getEndElement(), second.getEndElement());
        }
        return Base.compareDeep(one, other, true)
                && (!(one instanceof BaseDateTimeType first) || !(other instanceof BaseDateTimeType second)
                        || first.getPrecision() == second.getPrecision());
    }
}
