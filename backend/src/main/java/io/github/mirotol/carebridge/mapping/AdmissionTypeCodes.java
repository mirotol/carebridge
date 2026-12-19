package io.github.mirotol.carebridge.mapping;

import java.util.Map;
import java.util.Optional;

import org.hl7.fhir.r4.model.Coding;

/**
 * PV1-4 admission type (HL7 table 0007) to a FHIR coding. The official map keeps the v2 codes, because
 * FHIR has no code system of its own for this.
 *
 * @see <a href="https://hl7.org/fhir/uv/v2mappings/ConceptMap-table-hl70007-to-v2-0007.html">official map</a>
 */
final class AdmissionTypeCodes {

    private static final String SYSTEM = "http://terminology.hl7.org/CodeSystem/v2-0007";

    private static final Map<String, String> DISPLAY_BY_CODE = Map.of(
            "A", "Accident",
            "C", "Elective",
            "E", "Emergency",
            "L", "Labor and Delivery",
            "N", "Newborn (Birth in healthcare facility)",
            "R", "Routine",
            "U", "Urgent");

    private AdmissionTypeCodes() {
    }

    /** Returns nothing for a code outside the table. The caller decides what that means. */
    static Optional<Coding> toCoding(String code) {
        return Optional.ofNullable(DISPLAY_BY_CODE.get(code)).map(display -> new Coding(SYSTEM, code, display));
    }
}
