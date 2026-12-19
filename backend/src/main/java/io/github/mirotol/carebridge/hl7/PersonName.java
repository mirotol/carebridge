package io.github.mirotol.carebridge.hl7;

/** A name from PID-5. Any part may be null. */
public record PersonName(String family, String given, String middle, String suffix, String prefix) {
}
