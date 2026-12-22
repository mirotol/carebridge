package io.github.mirotol.carebridge.mapping;

import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Enumerations.AdministrativeGender;
import org.hl7.fhir.r4.model.HumanName;
import org.hl7.fhir.r4.model.Patient;

/**
 * What a resource says if a value is missing that US Core demands (ADR 28). Such a placeholder says only that nobody
 * has told us, so it never takes the place of anything that is known.
 *
 * @see <a href="https://hl7.org/fhir/us/core/STU6.1/general-requirements.html">US Core 6.1.0, "Missing Data"</a>
 */
public final class MissingValues {

    /**
     * For a value without a code. The example in US Core has the address of the code system here, which is a mistake.
     *
     * @see <a href="https://hl7.org/fhir/R4/extension-data-absent-reason.html">the extension</a>
     */
    private static final String EXTENSION = "http://hl7.org/fhir/StructureDefinition/data-absent-reason";

    /** @see <a href="https://hl7.org/fhir/R4/codesystem-data-absent-reason.html">the codes</a> */
    private static final String REASONS = "http://terminology.hl7.org/CodeSystem/data-absent-reason";

    /** "The value is expected to exist but is not known." */
    private static final Coding UNKNOWN = new Coding(REASONS, "unknown", "Unknown");

    /** "There is reason to expect (from the workflow) that the value may become known." */
    private static final Coding NOT_KNOWN_YET = new Coding(REASONS, "temp-unknown", "Temporarily Unknown");

    private MissingValues() {
    }

    static CodeableConcept unknown() {
        return new CodeableConcept(UNKNOWN.copy());
    }

    static CodeableConcept notKnownYet() {
        return new CodeableConcept(NOT_KNOWN_YET.copy());
    }

    /** Whether this says only that something is unknown, and nothing about the reason. */
    public static boolean isUnknown(CodeableConcept concept) {
        return isOnly(UNKNOWN, concept);
    }

    /** Whether this says only that something is not known yet. */
    public static boolean isNotKnownYet(CodeableConcept concept) {
        return isOnly(NOT_KNOWN_YET, concept);
    }

    private static boolean isOnly(Coding reason, CodeableConcept concept) {
        return !concept.hasText() && concept.getCoding().size() == 1
                && concept.hasCoding(reason.getSystem(), reason.getCode());
    }

    /** Another name, such as a maiden name, is enough. */
    static void fillIn(Patient patient) {
        HumanName unknown = new HumanName();
        unknown.addExtension(EXTENSION, new CodeType(UNKNOWN.getCode()));
        patient.getName().removeIf(unknown::equalsDeep);
        if (!patient.hasName()) {
            patient.addName(unknown);
        }
        // The codes for the gender have one of their own for this.
        if (!patient.hasGender()) {
            patient.setGender(AdministrativeGender.UNKNOWN);
        }
    }

    static void fillIn(Encounter visit) {
        visit.getType().removeIf(MissingValues::isUnknown);
        if (!visit.hasType()) {
            visit.addType(unknown());
        }
    }
}
