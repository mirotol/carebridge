package io.github.mirotol.carebridge.hl7;

import static io.github.mirotol.carebridge.hl7.Fields.value;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.MISSING_VALUE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNKNOWN_AUTHORITY;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNSUPPORTED;

import java.util.List;
import java.util.Optional;

import ca.uhn.hl7v2.HL7Exception;
import ca.uhn.hl7v2.model.Message;
import ca.uhn.hl7v2.model.v251.datatype.CX;
import ca.uhn.hl7v2.model.v251.message.ADT_A01;
import ca.uhn.hl7v2.model.v251.segment.PID;
import ca.uhn.hl7v2.model.v251.segment.PV1;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/** Reads what only an ADT^A01 message has: the visit, and when the event was recorded. */
final class AdmissionReader {

    private AdmissionReader() {
    }

    /** Adds to the issues whatever is wrong. If it adds any, the result is null or incomplete. */
    static Admission read(Message parsed, Hl7Properties.Source source, List<MessageIssue> issues) throws HL7Exception {
        if (!(parsed instanceof ADT_A01 message)) {
            issues.add(MessageIssue.error(UNSUPPORTED, "MSH-9", "The message structure must be ADT_A01"));
            return null;
        }
        PID patient = message.getPID();
        AssignedIdentifier recordNumber = PatientReader.readMedicalRecordNumber(patient, source, issues);
        PV1 visit = message.getPV1();
        // The library accepts a message without this segment, so its absence is checked here.
        if (visit.isEmpty()) {
            issues.add(MessageIssue.error(MISSING_VALUE, "PV1", "The visit segment is missing"));
            return null;
        }
        return new Admission(
                FieldValue.of(message.getEVN().getRecordedDateTime().getTime().getValue()),
                recordNumber,
                PatientReader.readName(patient),
                PatientReader.readBirthDate(patient),
                FieldValue.of(patient.getAdministrativeSex().getValue()),
                readVisitNumber(visit, source, issues),
                readPatientClass(visit, issues),
                FieldValue.of(visit.getAdmissionType().getValue()),
                FieldValue.of(visit.getAdmitDateTime().getTime().getValue()),
                source.timeZone());
    }

    private static AssignedIdentifier readVisitNumber(
            PV1 visit, Hl7Properties.Source source, List<MessageIssue> issues) {
        CX visitNumber = visit.getVisitNumber();
        if (value(visitNumber.getIDNumber().getValue()) == null) {
            issues.add(MessageIssue.error(MISSING_VALUE, "PV1-19", "The visit number is missing"));
            return null;
        }
        Optional<AssignedIdentifier> assigned = Fields.assigned(visitNumber, source.visitNumberSystems());
        if (assigned.isEmpty()) {
            issues.add(MessageIssue.error(UNKNOWN_AUTHORITY, "PV1-19",
                    "The visit number has no assigning authority that is configured for this source"));
        }
        return assigned.orElse(null);
    }

    private static String readPatientClass(PV1 visit, List<MessageIssue> issues) {
        String patientClass = value(visit.getPatientClass().getValue());
        if (patientClass == null) {
            issues.add(MessageIssue.error(MISSING_VALUE, "PV1-2", "The patient class is missing"));
        }
        return patientClass;
    }
}
