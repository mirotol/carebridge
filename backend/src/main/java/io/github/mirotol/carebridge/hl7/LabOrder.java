package io.github.mirotol.carebridge.hl7;

import java.util.List;

/**
 * One order with its results, from an OBR segment and the OBX segments that follow it.
 *
 * @param location          the segment, such as "OBR[1]" for the first one in the message
 * @param fillerOrderNumber OBR-3 or ORC-3, the number that the laboratory gave the order
 * @param service           OBR-4, what was ordered
 * @param observedFrom      OBR-7, usually when the specimen was taken
 * @param observedUntil     OBR-8, for something that took a while, such as collecting urine for a day
 * @param reportedAt        OBR-22
 * @param serviceSection    OBR-24, such as "HM" for hematology
 * @param status            OBR-25, such as "F" for final
 */
public record LabOrder(
        String location,
        AssignedIdentifier fillerOrderNumber,
        CodedText service,
        FieldValue<String> observedFrom,
        FieldValue<String> observedUntil,
        FieldValue<String> reportedAt,
        FieldValue<String> serviceSection,
        String status,
        List<LabResult> results) {

    public LabOrder {
        results = List.copyOf(results);
    }
}
