package io.github.mirotol.carebridge.hl7;

import java.util.List;

/**
 * One result of an order, from one OBX segment or from several that continue a text.
 *
 * @param location      the segment, such as "OBX[2]" for the second one in the message
 * @param identifier    made by CareBridge, because the message has none. It stays the same in every
 *                      message about this result
 * @param test          OBX-3, what was measured
 * @param unit          OBX-6, or null
 * @param abnormalFlags OBX-8, such as "H" for high
 * @param status        OBX-11, such as "F" for final
 * @param observedAt    OBX-14
 */
public record LabResult(
        String location,
        AssignedIdentifier identifier,
        CodedText test,
        FieldValue<ObservationValue> value,
        CodedText unit,
        FieldValue<String> referenceRange,
        List<String> abnormalFlags,
        String status,
        FieldValue<String> observedAt) {

    public LabResult {
        abnormalFlags = List.copyOf(abnormalFlags);
    }
}
