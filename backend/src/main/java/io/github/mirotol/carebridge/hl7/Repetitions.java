package io.github.mirotol.carebridge.hl7;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import ca.uhn.hl7v2.HL7Exception;
import ca.uhn.hl7v2.model.Composite;
import ca.uhn.hl7v2.model.Primitive;
import ca.uhn.hl7v2.model.Type;

/** Reads optional fields that can have several values, which are described by several parts each. */
final class Repetitions {

    interface Reader<S, T> {

        T read(S repetition) throws HL7Exception;
    }

    private Repetitions() {
    }

    /**
     * An empty repetition says nothing. HL7 even asks for one in front if the primary value is not sent. The field
     * removes what is known only if it has {@code ""} and no value at all.
     */
    static <S extends Composite, T> FieldValue<List<T>> read(S[] repetitions, Reader<S, T> reader)
            throws HL7Exception {
        var values = new ArrayList<T>();
        boolean deleted = false;
        for (S repetition : repetitions) {
            List<String> texts = texts(repetition).toList();
            if (texts.stream().anyMatch(text -> text(text) != null)) {
                values.add(reader.read(repetition));
            } else {
                deleted |= texts.contains(Fields.DELETED);
            }
        }
        if (!values.isEmpty()) {
            return new FieldValue.Present<>(List.copyOf(values));
        }
        return deleted ? new FieldValue.Deleted<>() : new FieldValue.Absent<>();
    }

    /**
     * If a sender forgets to escape a separator, the library keeps only what comes before it, so that
     * {@code a&b@example.com} becomes {@code a}. Such a value is cut, and not what somebody meant.
     */
    static boolean isCut(Type... parts) throws HL7Exception {
        for (Type part : parts) {
            if (SegmentReader.hasLeftOver(part)) {
                return true;
            }
        }
        return false;
    }

    static String text(Primitive value) {
        return text(value.getValue());
    }

    /**
     * An escaped line break or tab becomes a space. FHIR does not allow every control character, and one in a phone
     * number must not stop an admission.
     */
    private static String text(String raw) {
        return raw == null ? null : Fields.value(raw.replaceAll("[\\s\\p{Cntrl}]+", " "));
    }

    /** Every single value in it, at any depth. */
    private static Stream<String> texts(Type value) {
        return switch (value) {
            case Composite composite -> Stream.of(composite.getComponents()).flatMap(Repetitions::texts);
            case Primitive primitive when primitive.getValue() != null -> Stream.of(primitive.getValue());
            default -> Stream.empty();
        };
    }
}
