package io.github.mirotol.carebridge.hl7;

import java.time.ZoneId;

/**
 * What CareBridge needs from an ADT^A01 message. Codes and times are as sent: giving them meaning is
 * the job of the mapping package.
 *
 * @param recordedAt    EVN-2, when the sender recorded the admission. It is not when the patient was admitted
 * @param patientClass  PV1-2, such as "I" for inpatient
 * @param admissionType PV1-4, such as "E" for emergency
 * @param timeZone      the source's own zone, for times that do not state an offset
 */
public record Admission(
        FieldValue<String> recordedAt,
        AssignedIdentifier medicalRecordNumber,
        FieldValue<PersonName> name,
        FieldValue<String> birthDate,
        FieldValue<String> administrativeSex,
        AssignedIdentifier visitNumber,
        String patientClass,
        FieldValue<String> admissionType,
        FieldValue<String> admittedAt,
        ZoneId timeZone) implements MessageContent {
}
