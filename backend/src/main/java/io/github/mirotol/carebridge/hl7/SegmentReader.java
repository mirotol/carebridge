package io.github.mirotol.carebridge.hl7;

import static io.github.mirotol.carebridge.hl7.Fields.value;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.INVALID_VALUE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNSUPPORTED;

import java.util.ArrayList;
import java.util.List;

import ca.uhn.hl7v2.HL7Exception;
import ca.uhn.hl7v2.model.Composite;
import ca.uhn.hl7v2.model.Primitive;
import ca.uhn.hl7v2.model.Segment;
import ca.uhn.hl7v2.model.Type;
import ca.uhn.hl7v2.model.Varies;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/**
 * Reads the fields of one segment, for segments that can occur many times in a message. Every problem
 * says which of them is meant.
 *
 * <p>The library silently drops what does not fit the definition of a field: a second value, or what
 * follows a separator that the sender forgot to escape, so that {@code 10^9} becomes {@code 10}. In a
 * lab result this would be dangerous, so here it is a problem.
 */
final class SegmentReader {

    /** In CE and CWE: code, text and name of the code system, and then the same for an alternate code. */
    private static final int CODE_PARTS = 3;
    static final int ALTERNATE_CODE = 3;
    private static final int ORIGINAL_TEXT = 8;

    private final Segment segment;
    private final String location;
    private final Hl7Properties.Source source;
    private final List<MessageIssue> issues;
    private final List<MessageIssue> warnings;

    /** @param location the segment, such as "OBX[2]" */
    SegmentReader(Segment segment, String location, Hl7Properties.Source source,
            List<MessageIssue> issues, List<MessageIssue> warnings) {
        this.segment = segment;
        this.location = location;
        this.source = source;
        this.issues = issues;
        this.warnings = warnings;
    }

    String location() {
        return location;
    }

    void error(MessageIssue.Code code, int field, String description) {
        issues.add(MessageIssue.error(code, location + "-" + field, description));
    }

    void warn(MessageIssue.Code code, int field, String description) {
        warnings.add(MessageIssue.warning(code, location + "-" + field, description));
    }

    /** The first component of a field, which for most fields is all there is. */
    FieldValue<String> field(int field) throws HL7Exception {
        return FieldValue.of(part(single(field), 0));
    }

    /** Like {@link #field}, for a value that is needed. Returns null if it is absent, blank or deleted. */
    String requiredField(int field) throws HL7Exception {
        return value(part(single(field), 0));
    }

    /** Returns null if the field is empty or deleted. */
    CodedText coded(int field) throws HL7Exception {
        return coded(single(field));
    }

    CodedText coded(List<String> parts) {
        var codes = new ArrayList<CodedText.Code>();
        for (int start = 0; start <= ALTERNATE_CODE; start += CODE_PARTS) {
            String code = value(part(parts, start));
            String text = value(part(parts, start + 1));
            if (code != null || text != null) {
                codes.add(new CodedText.Code(
                        code, text, CodeSystems.find(value(part(parts, start + 2)), source)));
            }
        }
        String originalText = value(part(parts, ORIGINAL_TEXT));
        return codes.isEmpty() && originalText == null ? null : new CodedText(codes, originalText);
    }

    /** The components of a field that must not have more than one value. Empty if the field is empty. */
    List<String> single(int field) throws HL7Exception {
        return onlyOne(repeated(field), field);
    }

    List<String> onlyOne(List<List<String>> values, int field) {
        if (values.size() > 1) {
            error(UNSUPPORTED, field, "There is more than one value, which HL7 or CareBridge does not allow here");
        }
        return values.isEmpty() ? List.of() : values.getFirst();
    }

    /** The components of every value of a field. A component without a value is null. */
    List<List<String>> repeated(int field) throws HL7Exception {
        var values = new ArrayList<List<String>>();
        boolean leftOver = false;
        boolean controlCharacter = false;
        for (Type repetition : segment.getField(field)) {
            Type data = repetition instanceof Varies varies ? varies.getData() : repetition;
            Type[] components = data instanceof Composite composite ? composite.getComponents() : new Type[] {data};
            var parts = new ArrayList<String>();
            for (Type component : components) {
                // The fields we read have no component that is itself divided.
                String text = component instanceof Primitive primitive ? primitive.getValue() : null;
                parts.add(text);
                leftOver |= hasLeftOver(component);
                controlCharacter |= text != null && text.chars().anyMatch(c -> c < ' ' && c != '\t');
            }
            values.add(parts);
        }
        if (leftOver) {
            error(INVALID_VALUE, field, "The value contains a component or subcomponent separator where there must be "
                    + "none. If it belongs to the value, it has to be escaped");
        }
        if (controlCharacter) {
            error(INVALID_VALUE, field, "The value contains a control character");
        }
        return values;
    }

    /** Returns null if there is no such component. */
    static String part(List<String> parts, int index) {
        return index < parts.size() ? parts.get(index) : null;
    }

    /** Whether the library has dropped something that does not fit the definition of this value. */
    static boolean hasLeftOver(Type component) throws HL7Exception {
        var extra = component.getExtraComponents();
        for (int i = 0; i < extra.numComponents(); i++) {
            if (!extra.getComponent(i).isEmpty()) {
                return true;
            }
        }
        return false;
    }
}
