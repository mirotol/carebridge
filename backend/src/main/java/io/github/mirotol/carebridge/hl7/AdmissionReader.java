package io.github.mirotol.carebridge.hl7;

import static io.github.mirotol.carebridge.hl7.Fields.value;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.MISSING_VALUE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNKNOWN_AUTHORITY;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNSUPPORTED;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

import ca.uhn.hl7v2.HL7Exception;
import ca.uhn.hl7v2.model.Message;
import ca.uhn.hl7v2.model.v251.datatype.CX;
import ca.uhn.hl7v2.model.v251.message.ADT_A01;
import ca.uhn.hl7v2.model.v251.message.ADT_A03;
import ca.uhn.hl7v2.model.v251.message.ADT_A09;
import ca.uhn.hl7v2.model.v251.segment.EVN;
import ca.uhn.hl7v2.model.v251.segment.PID;
import ca.uhn.hl7v2.model.v251.segment.PV1;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageType;

/** Reads what only messages of an admission system have: the visit, and when the event was recorded. */
final class AdmissionReader {

    private AdmissionReader() {
    }

    /**
     * Adds to the issues whatever is wrong. If it adds any, the result is null or incomplete.
     *
     * @param type a discharge and a cancelled admission have structures of their own. The others have that of an
     *             admission
     */
    static Admission read(Message parsed, MessageType type, Hl7Properties.Source source, List<MessageIssue> issues)
            throws HL7Exception {
        String structure = switch (type) {
            case DISCHARGE -> "ADT_A03";
            case ADMISSION_CANCELLED -> "ADT_A09";
            default -> "ADT_A01";
        };
        return switch (parsed) {
            case ADT_A01 message when structure.equals("ADT_A01") ->
                    read(type, message.getEVN(), message.getPID(), message.getPV1(), source, issues);
            case ADT_A03 message when structure.equals("ADT_A03") ->
                    read(type, message.getEVN(), message.getPID(), message.getPV1(), source, issues);
            case ADT_A09 message when structure.equals("ADT_A09") ->
                    read(type, message.getEVN(), message.getPID(), message.getPV1(), source, issues);
            default -> {
                issues.add(MessageIssue.error(UNSUPPORTED, "MSH-9", "The message structure must be " + structure));
                yield null;
            }
        };
    }

    private static Admission read(MessageType type, EVN event, PID patient, PV1 visit,
            Hl7Properties.Source source, List<MessageIssue> issues) throws HL7Exception {
        AssignedIdentifier recordNumber = PatientReader.readMedicalRecordNumber(patient, source, issues);
        // An update can be about the patient only. HL7 still requires PV1 then, but not a visit number.
        boolean hasVisit = type != MessageType.PATIENT_UPDATE || hasVisitNumber(visit);
        // The library accepts a message without this segment, so its absence is checked here.
        if (hasVisit && visit.isEmpty()) {
            issues.add(MessageIssue.error(MISSING_VALUE, "PV1", "The visit segment is missing"));
            return null;
        }
        return new Admission(
                type,
                FieldValue.of(event.getRecordedDateTime().getTime().getValue()),
                recordNumber,
                PatientReader.readName(patient),
                PatientReader.readBirthDate(patient),
                FieldValue.of(patient.getAdministrativeSex().getValue()),
                ContactReader.read(patient),
                RaceAndEthnicityReader.read(patient),
                hasVisit ? readVisitNumber(visit, source, issues) : null,
                hasVisit ? readPatientClass(visit, issues) : null,
                FieldValue.of(visit.getAdmissionType().getValue()),
                FieldValue.of(visit.getAdmitDateTime().getTime().getValue()),
                readDischargeTime(visit, issues),
                FieldValue.of(event.getEventOccurred().getTime().getValue()),
                source.timeZone());
    }

    private static boolean hasVisitNumber(PV1 visit) {
        return value(visit.getVisitNumber().getIDNumber().getValue()) != null;
    }

    private static AssignedIdentifier readVisitNumber(
            PV1 visit, Hl7Properties.Source source, List<MessageIssue> issues) {
        if (!hasVisitNumber(visit)) {
            issues.add(MessageIssue.error(MISSING_VALUE, "PV1-19", "The visit number is missing"));
            return null;
        }
        CX visitNumber = visit.getVisitNumber();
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

    /** Version 2.5.1 lets this field repeat, unlike PV1-44, but does not say what a second value would mean. */
    private static FieldValue<String> readDischargeTime(PV1 visit, List<MessageIssue> issues) {
        List<String> times = Stream.of(visit.getDischargeDateTime())
                .map(time -> time.getTime().getValue())
                .filter(Objects::nonNull)
                .filter(time -> !time.isBlank())
                .distinct()
                .toList();
        if (times.size() > 1) {
            issues.add(MessageIssue.error(UNSUPPORTED, "PV1-45",
                    "There is more than one discharge time, and nothing says which one counts"));
        }
        return FieldValue.of(times.isEmpty() ? null : times.getFirst());
    }
}
