package io.github.mirotol.carebridge.hl7;

/** A result (OBX-5), in the form that OBX-2 announces. Numbers are still text, exactly as sent. */
public sealed interface ObservationValue {

    /** NM */
    record Numeric(String number) implements ObservationValue {
    }

    /**
     * SN, such as {@code >^100}, {@code ^100^-^200} or {@code ^1^:^128}. Every part may be null.
     */
    record Structured(String comparator, String number1, String separator, String number2)
            implements ObservationValue {
    }

    /** ST, TX or FT. Lines end with a line feed. */
    record Text(String text) implements ObservationValue {
    }

    /** CE or CWE */
    record Coded(CodedText code) implements ObservationValue {
    }
}
