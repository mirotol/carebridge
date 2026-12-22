package io.github.mirotol.carebridge.fhir;

import java.util.List;

import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Resource;

import io.github.mirotol.carebridge.mapping.LabResultsMapper;
import io.github.mirotol.carebridge.mapping.ServiceSectionCodes;

/**
 * The US Core profiles that CareBridge claims for what it writes, one for each type of resource (ADR 27).
 *
 * @see <a href="https://hl7.org/fhir/us/core/STU6.1/profiles-and-extensions.html">US Core 6.1.0 profiles</a>
 */
enum UsCoreProfile {

    PATIENT("us-core-patient"),
    ENCOUNTER("us-core-encounter"),
    LAB_REPORT("us-core-diagnosticreport-lab"),
    LAB_RESULT("us-core-observation-lab");

    /** Every address in the guide starts with this. */
    static final String GUIDE = "http://hl7.org/fhir/us/core/";

    private final String url;

    UsCoreProfile(String name) {
        url = GUIDE + "StructureDefinition/" + name;
    }

    /** Without a version, like the claims in the seed data. */
    String url() {
        return url;
    }

    /** The profile that we claim for resources of this type, or null if there is none. */
    static UsCoreProfile ofType(Resource resource) {
        return switch (resource) {
            case Patient patient -> PATIENT;
            case Encounter visit -> ENCOUNTER;
            case DiagnosticReport report -> LAB_REPORT;
            case Observation result -> LAB_RESULT;
            default -> null;
        };
    }

    /**
     * Whether this resource is meant to follow the profile of its type. If not, breaking the profile is no news for
     * anybody. The profiles for laboratories are not about a report from radiology.
     */
    static boolean isMeantFor(Resource resource) {
        return switch (resource) {
            // The profile demands a type, and most messages have none. Until we write that it is missing, every
            // admission would get the same warning.
            case Encounter visit -> visit.hasType();
            case DiagnosticReport report -> has(report.getCategory(), ServiceSectionCodes.laboratory());
            case Observation result -> has(result.getCategory(), LabResultsMapper.laboratory());
            default -> ofType(resource) != null;
        };
    }

    private static boolean has(List<CodeableConcept> categories, Coding wanted) {
        return categories.stream().anyMatch(category -> category.hasCoding(wanted.getSystem(), wanted.getCode()));
    }
}
