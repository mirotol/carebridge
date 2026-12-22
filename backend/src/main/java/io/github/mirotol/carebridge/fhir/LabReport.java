package io.github.mirotol.carebridge.fhir;

import java.util.List;

/**
 * A laboratory report with its results, which FHIR calls a DiagnosticReport and Observations. Nothing that could
 * change how a result is read is dropped without a word: what CareBridge cannot show is marked instead. Every field
 * except {@code resourceId} may be missing or empty.
 *
 * @param resourceId     the FHIR server's own ID, not an order number
 * @param orderNumbers   only identifiers marked as the laboratory's order numbers, so often none
 * @param name           what was ordered
 * @param status         the FHIR code as the server sent it, also if FHIR R4 does not define it
 * @param issued         when the laboratory released this version
 * @param hasMoreDetails whether the report has something else that matters, such as a conclusion or a PDF
 */
public record LabReport(
        String resourceId,
        List<OrderNumber> orderNumbers,
        String name,
        String status,
        Time observed,
        String issued,
        List<Result> results,
        boolean hasMoreDetails) {

    public LabReport {
        orderNumbers = List.copyOf(orderNumbers);
        results = List.copyOf(results);
    }

    /** @param system who assigned the number, or null if the report does not say */
    public record OrderNumber(String system, String value) {
    }

    /**
     * One result, or a report's link to one.
     *
     * @param found           false if the report refers to a result that the server did not return. Only the name may
     *                        be known then
     * @param status          like the status of the report. The value counts only together with it: that of a withdrawn
     *                        result ({@code entered-in-error}) is still here, as evidence
     * @param value           null if there is none
     * @param absentReason    why there is no value, if the result says so. Null if it says only that it is unknown
     * @param flags           such as "High". Several can apply
     * @param referenceRanges several can apply, for example for different groups of people
     * @param hasMoreDetails  whether the result has something else that matters, such as a comment or parts
     */
    public record Result(
            boolean found,
            String test,
            String status,
            Value value,
            String absentReason,
            List<String> flags,
            List<String> referenceRanges,
            Time observed,
            boolean hasMoreDetails) {

        public Result {
            flags = List.copyOf(flags);
            referenceRanges = List.copyOf(referenceRanges);
        }
    }

    /**
     * A value in words. Numbers are text, because JavaScript would turn 4.30 into 4.3.
     *
     * @param type the FHIR type, such as "Quantity"
     * @param text the whole value with its comparator and unit. Null if the value is a time, or if CareBridge cannot
     *             show it
     * @param time null unless the value is a date, a time with a date or a period
     */
    public record Value(String type, String text, Time time) {
    }

    /**
     * A moment or a period, with the offset and precision that it was recorded with.
     *
     * @param at    the moment, or null if it is a period
     * @param start null if it is a moment, or if nobody recorded the start
     * @param end   like {@code start}
     */
    public record Time(String at, String start, String end) {
    }
}
