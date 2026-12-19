package io.github.mirotol.carebridge.hl7;

import static io.github.mirotol.carebridge.hl7.Fields.value;
import static io.github.mirotol.carebridge.hl7.SegmentReader.part;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.INVALID_VALUE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.MISSING_VALUE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNSUPPORTED;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import ca.uhn.hl7v2.HL7Exception;
import io.github.mirotol.carebridge.hl7.FieldValue.Absent;
import io.github.mirotol.carebridge.hl7.FieldValue.Deleted;
import io.github.mirotol.carebridge.hl7.FieldValue.Present;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/** Reads the OBX segments of one order. */
final class ObservationReader {

    /** {@link MessageParser} makes the library write this into an empty OBX-2 that has a value in OBX-5. */
    static final String MISSING_TYPE = "?";

    /** The FHIR server compares no more than this many characters of an identifier. */
    static final int LONGEST_IDENTIFIER = 200;

    private static final Set<String> TEXT_TYPES = Set.of("ST", "TX", "FT");
    private static final Set<String> OTHER_TYPES = Set.of("NM", "SN", "CE", "CWE");

    private static final int VALUE_TYPE = 2;
    private static final int TEST = 3;
    private static final int SUB_ID = 4;
    private static final int VALUE = 5;
    private static final int UNIT = 6;
    private static final int REFERENCE_RANGE = 7;
    private static final int ABNORMAL_FLAGS = 8;
    private static final int STATUS = 11;
    private static final int OBSERVED_AT = 14;

    /** The start of "10^9/L" if the sender forgot to escape the separator in it. */
    private static final Pattern POWER_OF_TEN = Pattern.compile("[xX*]?10");
    private static final Pattern EXPONENT = Pattern.compile("[+-]?\\d{1,2}(/.*)?");

    private final AssignedIdentifier fillerOrderNumber;
    private final String resultSystem;
    private final char escape;
    private final List<MessageIssue> issues;
    private final Map<String, LabResult> results = new LinkedHashMap<>();

    /**
     * @param fillerOrderNumber null if it is not usable, which is then already an issue
     * @param resultSystem      null in the same case
     * @param escape            the escape character of the message, normally a backslash
     */
    ObservationReader(AssignedIdentifier fillerOrderNumber, String resultSystem, char escape,
            List<MessageIssue> issues) {
        this.fillerOrderNumber = fillerOrderNumber;
        this.resultSystem = resultSystem;
        this.escape = escape;
        this.issues = issues;
    }

    List<LabResult> results() {
        return List.copyOf(results.values());
    }

    void read(SegmentReader segment) throws HL7Exception {
        List<String> testParts = segment.single(TEST);
        String identity = identity(segment, testParts);
        var result = new LabResult(
                segment.location(),
                identifier(identity),
                segment.coded(testParts),
                readValue(segment),
                readUnit(segment),
                segment.field(REFERENCE_RANGE),
                readAbnormalFlags(segment),
                segment.requiredField(STATUS),
                segment.field(OBSERVED_AT));
        LabResult earlier = results.get(identity);
        if (earlier != null) {
            results.put(identity, join(earlier, result, segment));
            return;
        }
        if (result.status() == null) {
            segment.error(MISSING_VALUE, STATUS, "The status of the result is missing");
        }
        // Without an identity it cannot be a continuation, but it still counts as a result.
        results.put(identity == null ? segment.location() : identity, result);
    }

    /**
     * What tells a result from all others of the same order. The standard says that an empty sub-ID is
     * the same as 1. Returns null if there is an issue.
     *
     * @see <a href="https://www.hl7.eu/HL7v2x/v251/std251/ch07.html">HL7 v2.5.1, sections 7.4.2.3 and 7.4.2.4</a>
     */
    private String identity(SegmentReader segment, List<String> testParts) throws HL7Exception {
        String subId = Optional.ofNullable(segment.requiredField(SUB_ID)).orElse("1");
        // The alternate code serves only if it is the only one.
        int first = value(part(testParts, 0)) != null ? 0 : SegmentReader.ALTERNATE_CODE;
        String code = value(part(testParts, first));
        if (code == null) {
            segment.error(MISSING_VALUE, TEST,
                    "The test has no code, so a later correction of this result could not be recognized");
            return null;
        }
        String system = Optional.ofNullable(value(part(testParts, first + 2))).orElse("");
        String identity = joined(system, code, subId);
        if (fillerOrderNumber != null && identifierValue(identity).length() > LONGEST_IDENTIFIER) {
            segment.error(INVALID_VALUE, TEST,
                    "The order number, the code of the test and the sub-ID are too long to identify the result");
        }
        return identity;
    }

    private AssignedIdentifier identifier(String identity) {
        return fillerOrderNumber == null || identity == null
                ? null
                : new AssignedIdentifier(resultSystem, identifierValue(identity));
    }

    private String identifierValue(String identity) {
        return joined(fillerOrderNumber.value()) + "/" + identity;
    }

    /**
     * Joins texts with a slash. A slash within one of them is encoded, or else "A/B" and "C" would give
     * the same result as "A" and "B/C".
     */
    private static String joined(String... parts) {
        return Stream.of(parts)
                .map(part -> URLEncoder.encode(part, StandardCharsets.UTF_8))
                .collect(Collectors.joining("/"));
    }

    private FieldValue<ObservationValue> readValue(SegmentReader segment) throws HL7Exception {
        String type = Optional.ofNullable(segment.requiredField(VALUE_TYPE)).orElse(MISSING_TYPE);
        if (!type.equals(MISSING_TYPE) && !TEXT_TYPES.contains(type) && !OTHER_TYPES.contains(type)) {
            segment.error(UNSUPPORTED, VALUE_TYPE,
                    "Only values of the types NM, SN, ST, TX, FT, CE and CWE are supported");
            return new Absent<>();
        }
        List<List<String>> values = segment.repeated(VALUE);
        if (values.stream().flatMap(List::stream).allMatch(part -> part == null || part.isBlank())) {
            // Then the type may be missing too, for example if a test was cancelled.
            return new Absent<>();
        }
        if (type.equals(MISSING_TYPE)) {
            segment.error(MISSING_VALUE, VALUE_TYPE, "There is a value, but its type is missing");
            return new Absent<>();
        }
        if (TEXT_TYPES.contains(type)) {
            return readText(values, segment);
        }
        List<String> parts = segment.onlyOne(values, VALUE);
        if (parts.stream().allMatch(part -> value(part) == null)) {
            return new Deleted<>();
        }
        return new Present<>(switch (type) {
            case "NM" -> new ObservationValue.Numeric(value(part(parts, 0)));
            case "SN" -> new ObservationValue.Structured(
                    value(part(parts, 0)), value(part(parts, 1)), value(part(parts, 2)), value(part(parts, 3)));
            default -> new ObservationValue.Coded(segment.coded(parts));
        });
    }

    /** Each value of a repeated text field is a line. Spaces at the start of a line can be part of a table. */
    private FieldValue<ObservationValue> readText(List<List<String>> values, SegmentReader segment) {
        if (values.size() == 1 && value(values.getFirst().getFirst()) == null) {
            return new Deleted<>();
        }
        String quoted = Pattern.quote(String.valueOf(escape));
        String text = values.stream()
                .map(parts -> Optional.ofNullable(parts.getFirst()).orElse(""))
                // Both start a new line. Other commands, such as those for indents and highlighting, stay.
                .map(line -> line.replaceAll(quoted + "\\.(br|sp)" + quoted, "\n"))
                .collect(Collectors.joining("\n"))
                .stripTrailing();
        if (Pattern.compile(quoted + "[.HNCMXZ][^" + quoted + "\n]*" + quoted).matcher(text).find()) {
            segment.warn(UNSUPPORTED, VALUE, "The text contains formatting commands, which were kept as they are");
        }
        return text.isBlank() ? new Absent<>() : new Present<>(new ObservationValue.Text(text));
    }

    private static CodedText readUnit(SegmentReader segment) throws HL7Exception {
        List<String> parts = segment.single(UNIT);
        String code = value(part(parts, 0));
        String text = value(part(parts, 1));
        if (code != null && text != null
                && POWER_OF_TEN.matcher(code).matches() && EXPONENT.matcher(text).matches()) {
            segment.error(INVALID_VALUE, UNIT, "The unit contains a power of ten whose ^ was not escaped");
        }
        return segment.coded(parts);
    }

    private static List<String> readAbnormalFlags(SegmentReader segment) throws HL7Exception {
        return segment.repeated(ABNORMAL_FLAGS).stream()
                .map(parts -> value(part(parts, 0)))
                .filter(Objects::nonNull)
                .distinct()
                .toList();
    }

    /**
     * Puts the parts of one result together again. A text may continue over several segments. The standard
     * says that only the first one then has the status and everything else that describes the text, but some
     * senders repeat it.
     */
    private static LabResult join(LabResult first, LabResult next, SegmentReader segment) {
        Optional<List<String>> lines = lines(first, next);
        if (lines.isEmpty()) {
            segment.error(INVALID_VALUE, TEST, "The order already has a result for this test with the same sub-ID. "
                    + "Only a text may continue over several segments");
            return first;
        }
        boolean agrees = (next.unit() == null || next.unit().equals(first.unit()))
                && (next.referenceRange() instanceof Absent || next.referenceRange().equals(first.referenceRange()))
                && (next.abnormalFlags().isEmpty() || next.abnormalFlags().equals(first.abnormalFlags()))
                && (next.status() == null || next.status().equals(first.status()))
                && (next.observedAt() instanceof Absent || next.observedAt().equals(first.observedAt()));
        if (!agrees) {
            segment.error(INVALID_VALUE, TEST, "This segment continues the text of an earlier one, but has another "
                    + "unit, reference range, abnormal flag, status or time");
            return first;
        }
        FieldValue<ObservationValue> value = lines.get().isEmpty()
                ? first.value()
                : new Present<>(new ObservationValue.Text(String.join("\n", lines.get())));
        return new LabResult(first.location(), first.identifier(), first.test(), value, first.unit(),
                first.referenceRange(), first.abnormalFlags(), first.status(), first.observedAt());
    }

    /** Returns nothing if one of the results has a value that is not text. */
    private static Optional<List<String>> lines(LabResult... results) {
        var lines = new ArrayList<String>();
        for (LabResult result : results) {
            if (result.value() instanceof Present<ObservationValue>(var value)) {
                if (!(value instanceof ObservationValue.Text(var text))) {
                    return Optional.empty();
                }
                lines.add(text);
            }
        }
        return Optional.of(lines);
    }
}
