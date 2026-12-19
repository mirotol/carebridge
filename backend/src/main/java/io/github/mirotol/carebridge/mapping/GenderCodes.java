package io.github.mirotol.carebridge.mapping;

import java.util.Optional;

import org.hl7.fhir.r4.model.Enumerations.AdministrativeGender;

/**
 * PID-8 administrative sex (HL7 table 0001) to {@code Patient.gender}.
 *
 * @see <a href="https://hl7.org/fhir/uv/v2mappings/ConceptMap-table-hl70001-to-administrative-gender.html">official map</a>
 */
final class GenderCodes {

    private GenderCodes() {
    }

    /** Returns nothing for a code outside the table. The caller decides what that means. */
    static Optional<AdministrativeGender> toGender(String code) {
        return switch (code) {
            case "F" -> Optional.of(AdministrativeGender.FEMALE);
            case "M" -> Optional.of(AdministrativeGender.MALE);
            case "O", "A", "N" -> Optional.of(AdministrativeGender.OTHER);
            case "U" -> Optional.of(AdministrativeGender.UNKNOWN);
            default -> Optional.empty();
        };
    }
}
