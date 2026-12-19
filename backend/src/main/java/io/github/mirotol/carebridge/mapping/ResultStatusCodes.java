package io.github.mirotol.carebridge.mapping;

import java.util.Optional;

import org.hl7.fhir.r4.model.Observation.ObservationStatus;

/**
 * OBX-11 status of one result (HL7 table 0085) to {@code Observation.status}.
 *
 * <p>The official map leaves some codes out. Three of them are used here anyway, because the definition
 * of a FHIR status fits: {@code I} (results pending), {@code R} (not verified) and {@code S} (partial).
 * It also has the codes A, B and V, which version 2.5.1 does not.
 *
 * @see <a href="https://hl7.org/fhir/uv/v2mappings/ConceptMap-table-hl70085-to-observation-status.html">official map</a>
 * @see <a href="https://hl7.org/fhir/R4/codesystem-observation-status.html">FHIR definitions</a>
 */
final class ResultStatusCodes {

    private ResultStatusCodes() {
    }

    /**
     * Returns nothing for a code outside the table and for those that say nothing a FHIR status can
     * express: N (not asked), O (only describes the order) and U (final now, but the value is not repeated).
     */
    static Optional<ObservationStatus> toStatus(String code) {
        return switch (code) {
            case "F" -> Optional.of(ObservationStatus.FINAL);
            case "P", "R", "S" -> Optional.of(ObservationStatus.PRELIMINARY);
            case "I" -> Optional.of(ObservationStatus.REGISTERED);
            case "C" -> Optional.of(ObservationStatus.CORRECTED);
            case "D", "W" -> Optional.of(ObservationStatus.ENTEREDINERROR);
            case "X" -> Optional.of(ObservationStatus.CANCELLED);
            default -> Optional.empty();
        };
    }
}
