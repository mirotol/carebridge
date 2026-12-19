package io.github.mirotol.carebridge.hl7;

import java.util.Map;
import java.util.Optional;

import ca.uhn.hl7v2.model.v251.datatype.CX;

/** Reads single values, in the way that every kind of message needs them. */
final class Fields {

    /** HL7 v2 writes an explicitly deleted value as two quotes, which is not the same as no value. */
    static final String DELETED = "\"\"";

    private Fields() {
    }

    /** Returns null for an absent, blank or deleted value. None of them can serve as a required value. */
    static String value(String raw) {
        return raw == null || raw.isBlank() || raw.equals(DELETED) ? null : raw.strip();
    }

    /**
     * Translates the assigning authority of an identifier. Returns nothing if it has none that we know.
     *
     * @param systems the identifier system for each authority that is configured for the source
     */
    static Optional<AssignedIdentifier> assigned(CX identifier, Map<String, String> systems) {
        return assigned(
                value(identifier.getAssigningAuthority().getNamespaceID().getValue()),
                value(identifier.getIDNumber().getValue()),
                systems);
    }

    /** @param authority may be null */
    static Optional<AssignedIdentifier> assigned(String authority, String value, Map<String, String> systems) {
        return Optional.ofNullable(authority)
                .map(systems::get)
                .map(system -> new AssignedIdentifier(system, value));
    }
}
