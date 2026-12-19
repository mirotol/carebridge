package io.github.mirotol.carebridge.fhir;

/**
 * A business identifier, such as a medical record number. The value is only unique within its system:
 * two hospitals can both have a patient "12345", so the pair is what identifies someone.
 */
public record PatientIdentifier(String system, String value) {

    public PatientIdentifier {
        if (system == null || system.isBlank() || value == null || value.isBlank()) {
            throw new IllegalArgumentException("An identifier needs both a system and a value");
        }
    }

    /** Parses FHIR's {@code system|value} token notation. */
    public static PatientIdentifier parse(String token) {
        int separator = token.indexOf('|');
        if (separator < 0) {
            throw new IllegalArgumentException("Expected system|value but got: " + token);
        }
        return new PatientIdentifier(token.substring(0, separator), token.substring(separator + 1));
    }

    @Override
    public String toString() {
        return system + "|" + value;
    }
}
