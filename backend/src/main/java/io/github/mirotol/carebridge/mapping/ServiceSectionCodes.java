package io.github.mirotol.carebridge.mapping;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.hl7.fhir.r4.model.Coding;

/**
 * OBR-24 diagnostic service section (HL7 table 0074) to {@code DiagnosticReport.category}. The official map
 * keeps the v2 codes.
 *
 * @see <a href="https://hl7.org/fhir/uv/v2mappings/ConceptMap-table-hl70074-to-v2-0074.html">official map</a>
 */
public final class ServiceSectionCodes {

    private static final String SYSTEM = "http://terminology.hl7.org/CodeSystem/v2-0074";

    private static final Map<String, String> DISPLAY_BY_CODE = Map.ofEntries(
            Map.entry("AU", "Audiology"),
            Map.entry("BG", "Blood Gases"),
            Map.entry("BLB", "Blood Bank"),
            Map.entry("CG", "Cytogenetics"),
            Map.entry("CUS", "Cardiac Ultrasound"),
            Map.entry("CTH", "Cardiac Catheterization"),
            Map.entry("CT", "CAT Scan"),
            Map.entry("CH", "Chemistry"),
            Map.entry("CP", "Cytopathology"),
            Map.entry("EC", "Electrocardiac (e.g., EKG, EEC, Holter)"),
            Map.entry("EN", "Electroneuro (EEG, EMG,EP,PSG)"),
            Map.entry("GE", "Genetics"),
            Map.entry("HM", "Hematology"),
            Map.entry("ICU", "Bedside ICU Monitoring"),
            Map.entry("IMM", "Immunology"),
            Map.entry("LAB", "Laboratory"),
            Map.entry("MB", "Microbiology"),
            Map.entry("MCB", "Mycobacteriology"),
            Map.entry("MYC", "Mycology"),
            Map.entry("NMS", "Nuclear Medicine Scan"),
            Map.entry("NMR", "Nuclear Magnetic Resonance"),
            Map.entry("NRS", "Nursing Service Measures"),
            Map.entry("OUS", "OB Ultrasound"),
            Map.entry("OT", "Occupational Therapy"),
            Map.entry("OTH", "Other"),
            Map.entry("OSL", "Outside Lab"),
            Map.entry("PHR", "Pharmacy"),
            Map.entry("PT", "Physical Therapy"),
            Map.entry("PHY", "Physician (Hx. Dx, admission note, etc.)"),
            Map.entry("PF", "Pulmonary Function"),
            Map.entry("RAD", "Radiology"),
            Map.entry("RX", "Radiograph"),
            Map.entry("RUS", "Radiology Ultrasound"),
            Map.entry("RC", "Respiratory Care (therapy)"),
            Map.entry("RT", "Radiation Therapy"),
            Map.entry("SR", "Serology"),
            Map.entry("SP", "Surgical Pathology"),
            Map.entry("TX", "Toxicology"),
            Map.entry("VUS", "Vascular Ultrasound"),
            Map.entry("VR", "Virology"),
            Map.entry("XRC", "Cineradiograph"));

    /**
     * The sections whose results FHIR would call laboratory results. This is our own list.
     *
     * @see <a href="https://hl7.org/fhir/R4/codesystem-observation-category.html">definition of "laboratory"</a>
     */
    private static final Set<String> LABORATORY = Set.of(
            "BG", "BLB", "CG", "CH", "CP", "GE", "HM", "IMM", "LAB", "MB", "MCB", "MYC", "OSL", "SP", "SR", "TX", "VR");

    private ServiceSectionCodes() {
    }

    /** Returns nothing for a code outside the table. The caller decides what that means. */
    static Optional<Coding> toCoding(String code) {
        return Optional.ofNullable(DISPLAY_BY_CODE.get(code)).map(display -> new Coding(SYSTEM, code, display));
    }

    /**
     * What every report from a laboratory says, next to the section that did the work. Also what a report is about if
     * the message does not say.
     */
    public static Coding laboratory() {
        return toCoding("LAB").orElseThrow();
    }

    /** The categories of a report that comes from a laboratory. */
    public static List<Coding> laboratorySections() {
        return LABORATORY.stream().sorted().map(code -> toCoding(code).orElseThrow()).toList();
    }

    /** @param section may come from the FHIR server, where a coding need not have a code */
    static boolean isLaboratory(Coding section) {
        return SYSTEM.equals(section.getSystem()) && section.hasCode() && LABORATORY.contains(section.getCode());
    }
}
