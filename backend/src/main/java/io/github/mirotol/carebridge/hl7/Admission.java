package io.github.mirotol.carebridge.hl7;

import java.time.ZoneId;

import io.github.mirotol.carebridge.messaging.MessageType;

/**
 * What CareBridge needs from a message of the admission system: an admission (ADT^A01), an update (ADT^A08), a
 * discharge (ADT^A03), a cancelled discharge (ADT^A13) or a cancelled admission (ADT^A11). All of them describe the
 * patient and the visit as they are now, so they have the same fields. Codes and times are as sent: giving them
 * meaning is the job of the mapping package.
 *
 * @param type          which of the five it is
 * @param recordedAt    EVN-2, when the sender recorded the event. It is not when the event happened
 * @param contactDetails PID-11, PID-13 and PID-14
 * @param raceAndEthnicity PID-10 and PID-22
 * @param visitNumber   null if an update is about the patient only. The others always have one
 * @param patientClass  PV1-2, such as "I" for inpatient. Null if there is no visit number
 * @param admissionType PV1-4, such as "E" for emergency
 * @param dischargedAt  PV1-45
 * @param eventOccurredAt EVN-6, when the event happened. It can differ from when it was recorded
 * @param timeZone      the source's own zone, for times that do not state an offset
 */
public record Admission(
        MessageType type,
        FieldValue<String> recordedAt,
        AssignedIdentifier medicalRecordNumber,
        FieldValue<PersonName> name,
        FieldValue<String> birthDate,
        FieldValue<String> administrativeSex,
        ContactDetails contactDetails,
        RaceAndEthnicity raceAndEthnicity,
        AssignedIdentifier visitNumber,
        String patientClass,
        FieldValue<String> admissionType,
        FieldValue<String> admittedAt,
        FieldValue<String> dischargedAt,
        FieldValue<String> eventOccurredAt,
        ZoneId timeZone) implements MessageContent {
}
