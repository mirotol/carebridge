package io.github.mirotol.carebridge.mapping;

import org.hl7.fhir.r4.model.Identifier;

import io.github.mirotol.carebridge.hl7.AssignedIdentifier;

/** Translates identifiers to FHIR and recognizes them again. */
final class Identifiers {

    private static final String IDENTIFIER_TYPE = "http://terminology.hl7.org/CodeSystem/v2-0203";

    private Identifiers() {
    }

    /** @param typeCode from HL7 table 0203, such as "MR" */
    static Identifier toIdentifier(AssignedIdentifier assigned, String typeCode, String typeText) {
        var identifier = toIdentifier(assigned);
        identifier.getType().setText(typeText).addCoding().setSystem(IDENTIFIER_TYPE).setCode(typeCode);
        return identifier;
    }

    /** For an identifier that CareBridge made itself, which HL7 has no type for. */
    static Identifier toIdentifier(AssignedIdentifier assigned) {
        return new Identifier().setSystem(assigned.system()).setValue(assigned.value());
    }

    static boolean isSame(Identifier existing, AssignedIdentifier wanted) {
        return wanted.system().equals(existing.getSystem()) && wanted.value().equals(existing.getValue());
    }
}
