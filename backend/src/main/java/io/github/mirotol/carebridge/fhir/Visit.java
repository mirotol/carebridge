package io.github.mirotol.carebridge.fhir;

import java.util.List;

/**
 * A visit to a hospital or clinic, which FHIR calls an Encounter. Every field except {@code resourceId}
 * may be missing or empty. Base FHIR R4 requires a status and a class, but the server does not check this.
 *
 * @param resourceId   the FHIR server's own ID, not a visit number
 * @param visitNumbers only identifiers marked as visit numbers, so often none
 * @param visitClass   the kind of care, such as inpatient or emergency
 * @param types        empty if the visit only says that its type is unknown
 * @param start        kept as text, with the offset and precision it was recorded with
 * @param end          like {@code start}. Missing if the visit has not ended, or if nobody recorded it
 */
public record Visit(
        String resourceId,
        List<Number> visitNumbers,
        String status,
        Code visitClass,
        List<Type> types,
        String start,
        String end) {

    public Visit {
        visitNumbers = List.copyOf(visitNumbers);
        types = List.copyOf(types);
    }

    /** @param system who assigned the number, or null if the visit does not say */
    public record Number(String system, String value) {
    }

    /** @param display null if the visit has only the code. CareBridge does not make up a text for it */
    public record Code(String system, String code, String display) {
    }

    /**
     * @param text  the type in words, if the visit has it
     * @param codes the same type in one or more code systems
     */
    public record Type(String text, List<Code> codes) {

        public Type {
            codes = List.copyOf(codes);
        }
    }
}
