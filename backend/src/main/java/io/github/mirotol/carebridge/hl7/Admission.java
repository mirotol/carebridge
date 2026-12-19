package io.github.mirotol.carebridge.hl7;

/**
 * What CareBridge needs from an ADT^A01 message.
 *
 * @param patientClass the code from PV1-2 as sent, such as "I" for inpatient
 */
public record Admission(AssignedIdentifier medicalRecordNumber, AssignedIdentifier visitNumber, String patientClass) {
}
