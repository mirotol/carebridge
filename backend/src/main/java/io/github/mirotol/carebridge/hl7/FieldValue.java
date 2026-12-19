package io.github.mirotol.carebridge.hl7;

/**
 * The three things an HL7 v2 field can say. Treating the first two alike would either erase data that
 * the sender never mentioned, or keep data that the sender asked to remove.
 */
public sealed interface FieldValue<T> {

    /** {@code ||}: the message says nothing, so what we already know stays. */
    record Absent<T>() implements FieldValue<T> {
    }

    /** {@code |""|}: the value has been removed. */
    record Deleted<T>() implements FieldValue<T> {
    }

    /** The message gives a value. */
    record Present<T>(T value) implements FieldValue<T> {
    }

    static FieldValue<String> of(String raw) {
        if (raw == null || raw.isBlank()) {
            return new Absent<>();
        }
        return raw.strip().equals("\"\"") ? new Deleted<>() : new Present<>(raw.strip());
    }
}
