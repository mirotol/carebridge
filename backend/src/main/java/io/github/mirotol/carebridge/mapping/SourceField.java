package io.github.mirotol.carebridge.mapping;

import java.util.ArrayList;
import java.util.List;

import org.hl7.fhir.r4.model.Base;
import org.hl7.fhir.r4.model.StringType;
import org.hl7.fhir.r4.model.Type;

import io.github.mirotol.carebridge.hl7.FieldValue;

/**
 * Remembers which HL7 field an entry of a list came from, in an extension on the entry (ADR 29). Several fields and
 * other systems share one list, and nothing else in an entry says who wrote it: a mobile number from PID-13 looks like
 * one from PID-14, and like one that another system has added.
 */
final class SourceField {

    /** Our own. It holds only the name of the field, such as "PID-13". */
    static final String EXTENSION = "https://carebridge.example/fhir/StructureDefinition/hl7-v2-field";

    private SourceField() {
    }

    /**
     * Replaces the entries that came from this field with what it says now. All others stay as they are, and a field
     * that says nothing new changes nothing, not even the order.
     *
     * @param entries the list in the resource
     * @param said    all that the field says, without the extension
     */
    static <T extends Type> void apply(List<T> entries, String field, FieldValue<List<T>> said) {
        List<T> now = switch (said) {
            case FieldValue.Absent<List<T>>() -> null;
            case FieldValue.Deleted<List<T>>() -> List.of();
            case FieldValue.Present<List<T>>(var values) -> values.stream()
                    // If another system says the same already, a new entry would be no news. And if a system drops our
                    // extension, there would be one more after every message. One that is there already stays.
                    .filter(value -> !contains(entries, value) || contains(entries, marked(value, field)))
                    .map(value -> marked(value, field))
                    .toList();
        };
        if (now == null) {
            return;
        }
        List<T> before = entries.stream().filter(entry -> isFrom(field, entry)).toList();
        if (Base.compareDeep(before, now, true)) {
            return;
        }
        int position = before.isEmpty() ? entries.size() : entries.indexOf(before.getFirst());
        var result = new ArrayList<T>(entries);
        result.removeIf(entry -> isFrom(field, entry));
        result.addAll(position, now);
        entries.clear();
        entries.addAll(result);
    }

    private static boolean contains(List<? extends Type> entries, Type value) {
        return entries.stream().anyMatch(value::equalsDeep);
    }

    private static <T extends Type> T marked(T value, String field) {
        @SuppressWarnings("unchecked")
        T copy = (T) value.copy();
        copy.addExtension(EXTENSION, new StringType(field));
        return copy;
    }

    private static boolean isFrom(String field, Type entry) {
        return entry.getExtension().stream().anyMatch(extension -> EXTENSION.equals(extension.getUrl())
                && extension.getValue() instanceof StringType name && field.equals(name.getValue()));
    }
}
