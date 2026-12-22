package io.github.mirotol.carebridge.fhir;

import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.hl7.fhir.r4.model.BaseDateTimeType;
import org.hl7.fhir.r4.model.BooleanType;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.IntegerType;
import org.hl7.fhir.r4.model.Observation.ObservationReferenceRangeComponent;
import org.hl7.fhir.r4.model.Period;
import org.hl7.fhir.r4.model.PrimitiveType;
import org.hl7.fhir.r4.model.Quantity;
import org.hl7.fhir.r4.model.Range;
import org.hl7.fhir.r4.model.Ratio;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.TimeType;
import org.hl7.fhir.r4.model.Type;

import io.github.mirotol.carebridge.mapping.MissingValues;

/**
 * Writes FHIR values as text for people. Every digit, comparator and unit stays, because leaving one out could make
 * somebody read another result. Whatever cannot be written completely gives null.
 *
 * @see <a href="https://hl7.org/fhir/R4/observation-definitions.html#Observation.value_x_">types of a result</a>
 */
final class ValueTexts {

    private ValueTexts() {
    }

    static LabReport.Value toValue(Type value) {
        LabReport.Time time = toTime(value);
        return new LabReport.Value(value.fhirType(), time == null ? text(value) : null, time);
    }

    private static String text(Type value) {
        return switch (value) {
            case Quantity quantity -> ofQuantity(quantity);
            case Range range -> ofRange(range);
            case Ratio ratio -> ofRatio(ratio);
            case CodeableConcept concept -> ofConcept(concept);
            case StringType text -> text.getValue();
            case BooleanType truth -> truth.getValueAsString();
            case IntegerType number -> number.getValueAsString();
            case TimeType time -> time.getValue();
            // SampledData, a curve. The FHIR library could also read types that a later version adds.
            default -> null;
        };
    }

    /** Returns null if it is neither a moment nor a period. */
    static LabReport.Time toTime(Type value) {
        return switch (value) {
            // The text as the server sent it. A Java date would lose the offset and the precision.
            case BaseDateTimeType moment when moment.hasValue() -> new LabReport.Time(moment.getValueAsString(), null, null);
            case Period period when period.hasStart() || period.hasEnd() -> new LabReport.Time(
                    null, period.getStartElement().getValueAsString(), period.getEndElement().getValueAsString());
            case null, default -> null;
        };
    }

    /** CareBridge does not make up a text for a code, and a code alone could be taken for a number. */
    static String ofConcept(CodeableConcept concept) {
        if (concept.hasText()) {
            return concept.getText();
        }
        return concept.getCoding().stream().map(Coding::getDisplay).filter(Objects::nonNull).findFirst()
                .or(() -> concept.getCoding().stream().filter(Coding::hasCode).findFirst()
                        .map(coding -> coding.getCode() + " (a code from "
                                + (coding.hasSystem() ? coding.getSystem() : "an unknown system") + ")"))
                .orElse(null);
    }

    /** Returns null if there is no reason, or if it says only that the value is unknown, which is no news. */
    static String ofAbsentReason(CodeableConcept reason) {
        if (MissingValues.isUnknown(reason)) {
            return null;
        }
        return MissingValues.isNotKnownYet(reason) ? "Not known yet" : ofConcept(reason);
    }

    private static String ofQuantity(Quantity quantity) {
        String number = number(quantity);
        return number == null ? null : withUnit(number, quantity);
    }

    private static String number(Quantity quantity) {
        if (!quantity.hasValue()) {
            return null;
        }
        String number = quantity.getValue().toPlainString();
        String comparator = quantity.getComparatorElement().getValueAsString();
        return comparator == null ? number : comparator + " " + number;
    }

    private static String unit(Quantity quantity) {
        return quantity.hasUnit() ? quantity.getUnit() : quantity.getCode();
    }

    private static String withUnit(String number, Quantity quantity) {
        String unit = unit(quantity);
        return unit == null ? number : number + " " + unit;
    }

    /** FHIR: a missing end of a range is not known. It does not mean that there is no limit. */
    private static String ofRange(Range range) {
        String low = number(range.getLow());
        String high = number(range.getHigh());
        if (low == null && high == null) {
            return null;
        }
        return between(low == null ? "unknown" : low, range.getLow(), high == null ? "unknown" : high, range.getHigh());
    }

    private static String between(String low, Quantity lowest, String high, Quantity highest) {
        // The unit of both is written once, or after the number that it belongs to.
        String first = Objects.equals(unit(lowest), unit(highest)) ? low : withUnit(low, lowest);
        return first + " to " + withUnit(high, highest);
    }

    private static String ofRatio(Ratio ratio) {
        String numerator = ofQuantity(ratio.getNumerator());
        String denominator = ofQuantity(ratio.getDenominator());
        if (numerator == null || denominator == null) {
            return null;
        }
        // A titer is written 1:160.
        boolean plain = !(numerator + denominator).contains(" ");
        return numerator + (plain ? ":" : " : ") + denominator;
    }

    /**
     * FHIR: one missing limit means that there is none. Says for whom the range is, because a result can have
     * several.
     */
    static String ofReferenceRange(ObservationReferenceRangeComponent range) {
        String limits = range.hasText() ? range.getText() : limits(range);
        String scope = Stream.of(
                        Stream.of(ofConcept(range.getType())),
                        range.getAppliesTo().stream().map(ValueTexts::ofConcept),
                        Stream.of(range.hasAge() ? age(range.getAge()) : null))
                .flatMap(part -> part).filter(Objects::nonNull).collect(Collectors.joining(", "));
        if (limits == null) {
            return null;
        }
        return scope.isEmpty() ? limits : limits + " (" + scope + ")";
    }

    private static String limits(ObservationReferenceRangeComponent range) {
        String low = number(range.getLow());
        String high = number(range.getHigh());
        if (low != null && high != null) {
            return between(low, range.getLow(), high, range.getHigh());
        }
        if (low != null) {
            return "at least " + withUnit(low, range.getLow());
        }
        return high == null ? null : "at most " + withUnit(high, range.getHigh());
    }

    private static String age(Range age) {
        String range = ofRange(age);
        return range == null ? null : "age " + range;
    }
}
