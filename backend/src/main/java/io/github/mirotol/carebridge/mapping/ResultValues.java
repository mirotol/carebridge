package io.github.mirotol.carebridge.mapping;

import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.INVALID_VALUE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNSUPPORTED;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import org.hl7.fhir.r4.model.Quantity;
import org.hl7.fhir.r4.model.Quantity.QuantityComparator;
import org.hl7.fhir.r4.model.Range;
import org.hl7.fhir.r4.model.Ratio;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.Type;

import io.github.mirotol.carebridge.hl7.CodeSystems;
import io.github.mirotol.carebridge.hl7.CodedText;
import io.github.mirotol.carebridge.hl7.ObservationValue;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/**
 * Translates a result and its unit (OBX-5 and OBX-6) to {@code Observation.value[x]}. Whatever could be
 * understood in two ways is an error: a wrong value is worse than a missing one.
 *
 * @see <a href="https://hl7.org/fhir/uv/v2mappings/ConceptMap-segment-obx-to-observation.html">official map</a>
 */
final class ResultValues {

    /** No exponent, unlike Java and FHIR. */
    private static final Pattern NUMBER = Pattern.compile("[+-]?(\\d+\\.?\\d*|\\.\\d+)");

    private final CodedText unit;
    private final Predicate<String> isUcum;
    private final String location;
    private final List<MessageIssue> issues;

    /**
     * @param unit     may be null
     * @param location the segment, such as "OBX[2]"
     */
    ResultValues(CodedText unit, Predicate<String> isUcum, String location, List<MessageIssue> issues) {
        this.unit = unit;
        this.isUcum = isUcum;
        this.location = location;
        this.issues = issues;
    }

    /** Returns null if it added an error. */
    Type toValue(ObservationValue value) {
        return switch (value) {
            case ObservationValue.Numeric(var number) -> quantity(number);
            case ObservationValue.Structured structured -> structured(structured);
            case ObservationValue.Text(var text) -> withoutUnit(new StringType(text));
            case ObservationValue.Coded(var code) ->
                    withoutUnit(Concepts.toConcept(code, location + "-5", issues));
        };
    }

    private Type structured(ObservationValue.Structured value) {
        String comparator = Optional.ofNullable(value.comparator()).orElse("=");
        String separator = Optional.ofNullable(value.separator()).orElse("");
        boolean exact = comparator.equals("=");
        boolean oneNumber = value.number1() != null && value.number2() == null;
        boolean twoNumbers = value.number1() != null && value.number2() != null;
        if (oneNumber && separator.isEmpty() && !comparator.equals("<>")) {
            Quantity quantity = quantity(value.number1());
            return quantity == null || exact ? quantity : withComparator(quantity, comparator);
        }
        if (twoNumbers && separator.equals("-") && exact) {
            return range(value.number1(), value.number2());
        }
        if (twoNumbers && (separator.equals(":") || separator.equals("/")) && exact) {
            return ratio(value.number1(), value.number2());
        }
        // FHIR cannot express these as numbers: "not equal to 5", and "2+" for a test strip.
        if (oneNumber && separator.isEmpty()) {
            return withoutUnit(number(value.number1()) == null ? null : new StringType("<>" + value.number1()));
        }
        if (oneNumber && separator.equals("+") && exact) {
            return withoutUnit(number(value.number1()) == null ? null : new StringType(value.number1() + "+"));
        }
        return unclear("The parts of the structured number (SN) do not make sense together");
    }

    private Quantity withComparator(Quantity quantity, String comparator) {
        return switch (comparator) {
            case "<" -> quantity.setComparator(QuantityComparator.LESS_THAN);
            case "<=" -> quantity.setComparator(QuantityComparator.LESS_OR_EQUAL);
            case ">" -> quantity.setComparator(QuantityComparator.GREATER_THAN);
            case ">=" -> quantity.setComparator(QuantityComparator.GREATER_OR_EQUAL);
            default -> unclear("The comparator of the structured number (SN) is not one that HL7 defines");
        };
    }

    private Range range(String low, String high) {
        Quantity lowest = quantity(low);
        Quantity highest = lowest == null ? null : quantity(high);
        if (highest == null) {
            return null;
        }
        return lowest.getValue().compareTo(highest.getValue()) > 0
                ? unclear("The range starts with the higher number")
                : new Range().setLow(lowest).setHigh(highest);
    }

    /** A unit could belong to the first number, to both or to the result of the division. */
    private Type ratio(String numerator, String denominator) {
        BigDecimal first = number(numerator);
        BigDecimal second = first == null ? null : number(denominator);
        return second == null ? null : withoutUnit(new Ratio()
                .setNumerator(new Quantity().setValue(first))
                .setDenominator(new Quantity().setValue(second)));
    }

    private Quantity quantity(String number) {
        BigDecimal value = number(number);
        if (value == null) {
            return null;
        }
        var quantity = new Quantity().setValue(value);
        if (unit != null) {
            addUnit(quantity);
        }
        return quantity;
    }

    /** Keeps every digit, also zeros at the end: 5.10 was measured more precisely than 5.1. */
    private BigDecimal number(String text) {
        return text != null && NUMBER.matcher(text).matches()
                ? new BigDecimal(text)
                : unclear("The value is not a number, although its type says so");
    }

    /**
     * The text is for people. Only a UCUM code lets a computer compare results, and only the sender can say
     * that a code is one: without a code system, HL7 v2.5.1 means ISO+, which has other codes.
     */
    private void addUnit(Quantity quantity) {
        CodedText.Code first = unit.codes().isEmpty() ? null : unit.codes().getFirst();
        if (first == null) {
            return;
        }
        quantity.setUnit(first.text() != null ? first.text() : first.code());
        List<String> named = unit.codes().stream()
                .filter(code -> CodeSystems.UCUM.equals(code.system()) && code.code() != null)
                .map(CodedText.Code::code).toList();
        named.stream().filter(isUcum).findFirst()
                .ifPresent(code -> quantity.setSystem(CodeSystems.UCUM).setCode(code));
        if (!named.isEmpty() && !quantity.hasCode()) {
            // A range has two quantities with the same unit.
            var warning = MessageIssue.warning(INVALID_VALUE, location + "-6",
                    "The unit is not a valid UCUM code, so it was kept only as text");
            if (!issues.contains(warning)) {
                issues.add(warning);
            }
        }
    }

    /** Leaving the unit out would turn "5 mg/dL" into "5". */
    private Type withoutUnit(Type value) {
        if (value != null && unit != null) {
            issues.add(MessageIssue.error(UNSUPPORTED, location + "-6", "A unit is supported only with a single "
                    + "number or a range, so the value must have the type NM or SN and one of these forms"));
            return null;
        }
        return value;
    }

    private <T> T unclear(String description) {
        issues.add(MessageIssue.error(INVALID_VALUE, location + "-5", description));
        return null;
    }
}
