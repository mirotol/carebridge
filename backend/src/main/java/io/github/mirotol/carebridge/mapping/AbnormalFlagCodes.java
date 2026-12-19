package io.github.mirotol.carebridge.mapping;

import java.util.Map;
import java.util.Optional;

import org.hl7.fhir.r4.model.Coding;

/**
 * OBX-8 abnormal flags (HL7 table 0078) to {@code Observation.interpretation}. The codes stay the same and
 * only get the URI that FHIR uses. Table 0078 is user-defined, so a laboratory may also send codes that
 * version 2.5.1 does not list. Those in the official map are used.
 *
 * @see <a href="https://hl7.org/fhir/uv/v2mappings/ConceptMap-table-hl70078-to-v3-observationinterpretation.html">official map</a>
 */
final class AbnormalFlagCodes {

    private static final String SYSTEM = "http://terminology.hl7.org/CodeSystem/v3-ObservationInterpretation";

    private static final Map<String, String> DISPLAY_BY_CODE = Map.ofEntries(
            Map.entry("<", "Off scale low"),
            Map.entry(">", "Off scale high"),
            Map.entry("A", "Abnormal"),
            Map.entry("AA", "Critical abnormal"),
            Map.entry("B", "Better"),
            Map.entry("CAR", "Carrier"),
            Map.entry("D", "Significant change down"),
            Map.entry("DET", "Detected"),
            Map.entry("E", "Equivocal"),
            Map.entry("EX", "outside threshold"),
            Map.entry("EXP", "Expected"),
            Map.entry("H", "High"),
            Map.entry("HH", "Critical high"),
            Map.entry("HU", "Significantly high"),
            Map.entry("I", "Intermediate"),
            Map.entry("IE", "Insufficient evidence"),
            Map.entry("IND", "Indeterminate"),
            Map.entry("L", "Low"),
            Map.entry("LL", "Critical low"),
            Map.entry("LU", "Significantly low"),
            Map.entry("MS", "moderately susceptible"),
            Map.entry("N", "Normal"),
            Map.entry("NCL", "No CLSI defined breakpoint"),
            Map.entry("ND", "Not detected"),
            Map.entry("NEG", "Negative"),
            Map.entry("NR", "Non-reactive"),
            Map.entry("NS", "Non-susceptible"),
            Map.entry("POS", "Positive"),
            Map.entry("R", "Resistant"),
            Map.entry("RR", "Reactive"),
            Map.entry("S", "Susceptible"),
            Map.entry("SDD", "Susceptible-dose dependent"),
            Map.entry("SYN-R", "Synergy - resistant"),
            Map.entry("SYN-S", "Synergy - susceptible"),
            Map.entry("U", "Significant change up"),
            Map.entry("VS", "very susceptible"),
            Map.entry("UNE", "Unexpected"),
            Map.entry("W", "Worse"),
            Map.entry("WR", "Weakly reactive"));

    private AbnormalFlagCodes() {
    }

    /** Returns nothing for a code outside the map. The caller decides what that means. */
    static Optional<Coding> toCoding(String code) {
        return Optional.ofNullable(DISPLAY_BY_CODE.get(code)).map(display -> new Coding(SYSTEM, code, display));
    }
}
