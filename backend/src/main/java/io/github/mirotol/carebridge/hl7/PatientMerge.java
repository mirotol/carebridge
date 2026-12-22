package io.github.mirotol.carebridge.hl7;

import java.time.ZoneId;

/**
 * What CareBridge needs from a message that merges two patients (ADT^A40): two record numbers are the same person, and
 * one of them is not used any more. Times are as sent.
 *
 * @param recordedAt      EVN-2, when the sender recorded the event
 * @param survivingNumber PID-3, the record number that stays
 * @param retiredNumber   MRG-1, the one that must not be used again. Never the same as the surviving one
 * @param birthDate       PID-7, only to check that this is the right person
 * @param timeZone        the source's own zone, for times that do not state an offset
 */
public record PatientMerge(
        FieldValue<String> recordedAt,
        AssignedIdentifier survivingNumber,
        AssignedIdentifier retiredNumber,
        FieldValue<String> birthDate,
        ZoneId timeZone) implements MessageContent {
}
