package io.github.mirotol.carebridge.hl7;

/**
 * An identifier from a message, with its assigning authority already translated to the URI agreed for
 * that source. The same value from two hospitals gives two different identifiers.
 */
public record AssignedIdentifier(String system, String value) {
}
