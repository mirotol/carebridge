package io.github.mirotol.carebridge.mapping;

import java.util.Optional;
import java.util.stream.Stream;

import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Encounter.EncounterStatus;

/**
 * PV1-2 patient class (HL7 table 0004) to {@code Encounter.class} and {@code Encounter.status}.
 *
 * @see <a href="https://hl7.org/fhir/uv/v2mappings/ConceptMap-table-hl70004-to-v3-actcode.html">official class map</a>
 * @see <a href="https://hl7.org/fhir/uv/v2mappings/ConceptMap-table-hl70004-to-encounter-status.html">official status map</a>
 */
final class PatientClassCodes {

    private static final String SYSTEM_V2 = "http://terminology.hl7.org/CodeSystem/v2-0004";
    private static final String SYSTEM_V3 = "http://terminology.hl7.org/CodeSystem/v3-ActCode";

    private PatientClassCodes() {
    }

    /** Finds the patient class of a visit on the server. Returns nothing if CareBridge would not write such a one. */
    static Optional<PatientClass> of(Coding encounterClass) {
        return Stream.of("E", "I", "O", "P", "R", "B", "C", "N", "U")
                .flatMap(code -> toPatientClass(code).stream())
                .filter(known -> known.encounterClass().getSystem().equals(encounterClass.getSystem())
                        && known.encounterClass().getCode().equals(encounterClass.getCode()))
                .findFirst();
    }

    /** Returns nothing for a code outside the table. The caller decides what that means. */
    static Optional<PatientClass> toPatientClass(String code) {
        return switch (code) {
            case "E" -> Optional.of(new PatientClass(
                    new Coding(SYSTEM_V3, "EMER", "emergency"),
                    EncounterStatus.INPROGRESS));
            case "I" -> Optional.of(new PatientClass(
                    new Coding(SYSTEM_V3, "IMP", "inpatient encounter"),
                    EncounterStatus.INPROGRESS));
            case "O" -> Optional.of(new PatientClass(
                    new Coding(SYSTEM_V3, "AMB", "ambulatory"),
                    EncounterStatus.INPROGRESS));
            case "P" -> Optional.of(new PatientClass(
                    new Coding(SYSTEM_V3, "PRENC", "pre-admission"),
                    EncounterStatus.PLANNED));
            // FHIR has no code of its own for the rest, so they keep their HL7 v2 code.
            case "R" -> Optional.of(new PatientClass(
                    new Coding(SYSTEM_V2, "R", "Recurring patient"),
                    EncounterStatus.INPROGRESS));
            case "B" -> Optional.of(new PatientClass(
                    new Coding(SYSTEM_V2, "B", "Obstetrics"),
                    EncounterStatus.INPROGRESS));
            case "C" -> Optional.of(new PatientClass(
                    new Coding(SYSTEM_V2, "C", "Commercial Account"),
                    EncounterStatus.INPROGRESS));
            case "N" -> Optional.of(new PatientClass(
                    new Coding(SYSTEM_V2, "N", "Not Applicable"),
                    EncounterStatus.INPROGRESS));
            case "U" -> Optional.of(new PatientClass(
                    new Coding(SYSTEM_V2, "U", "Unknown"),
                    EncounterStatus.UNKNOWN));
            default -> Optional.empty();
        };
    }
}
