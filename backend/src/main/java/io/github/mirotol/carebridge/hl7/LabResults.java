package io.github.mirotol.carebridge.hl7;

import java.time.ZoneId;
import java.util.List;

import io.github.mirotol.carebridge.messaging.MessageIssue;

/**
 * What CareBridge needs from an ORU^R01 message. Codes and times are as sent: giving them meaning is the
 * job of the mapping package. {@link MessageParser} does not accept such messages yet, because the rules
 * for corrections are still missing.
 *
 * @param birthDate   only to check that the record number leads to the right patient
 * @param visitNumber PV1-19, or null if the message has none that we can use
 * @param timeZone    the source's own zone, for times that do not state an offset
 * @param warnings    what was left out while reading although somebody may miss it
 */
public record LabResults(
        AssignedIdentifier medicalRecordNumber,
        FieldValue<String> birthDate,
        AssignedIdentifier visitNumber,
        List<LabOrder> orders,
        ZoneId timeZone,
        List<MessageIssue> warnings) implements MessageContent {

    public LabResults {
        orders = List.copyOf(orders);
        warnings = List.copyOf(warnings);
    }
}
