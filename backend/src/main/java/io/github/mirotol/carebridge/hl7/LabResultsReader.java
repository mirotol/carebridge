package io.github.mirotol.carebridge.hl7;

import static io.github.mirotol.carebridge.hl7.Fields.value;
import static io.github.mirotol.carebridge.hl7.SegmentReader.part;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.AMBIGUOUS_PATIENT;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.INVALID_VALUE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.MISSING_VALUE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNKNOWN_AUTHORITY;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNREADABLE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNSUPPORTED;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import ca.uhn.hl7v2.HL7Exception;
import ca.uhn.hl7v2.model.AbstractGroup;
import ca.uhn.hl7v2.model.Message;
import ca.uhn.hl7v2.model.Structure;
import ca.uhn.hl7v2.model.v251.datatype.CX;
import ca.uhn.hl7v2.model.v251.group.ORU_R01_OBSERVATION;
import ca.uhn.hl7v2.model.v251.group.ORU_R01_ORDER_OBSERVATION;
import ca.uhn.hl7v2.model.v251.group.ORU_R01_PATIENT;
import ca.uhn.hl7v2.model.v251.group.ORU_R01_SPECIMEN;
import ca.uhn.hl7v2.model.v251.message.ORU_R01;
import ca.uhn.hl7v2.model.v251.segment.NTE;
import ca.uhn.hl7v2.parser.EncodingCharacters;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/**
 * Reads an ORU^R01 message: one patient, and one or more orders with their results. Segments that can
 * occur several times are counted through the whole message, so "OBX[3]" is the third OBX segment,
 * whatever its own number in OBX-1 says.
 */
final class LabResultsReader {

    private static final int FILLER_ORDER_NUMBER = 3;
    private static final int SERVICE = 4;
    private static final int OBSERVED_FROM = 7;
    private static final int OBSERVED_UNTIL = 8;
    private static final int REPORTED_AT = 22;
    private static final int SERVICE_SECTION = 24;
    private static final int STATUS = 25;

    private final Hl7Properties.Source source;
    private final List<MessageIssue> issues;
    private final List<MessageIssue> warnings = new ArrayList<>();
    private final Set<AssignedIdentifier> orderNumbers = new HashSet<>();
    private int observations;

    private LabResultsReader(Hl7Properties.Source source, List<MessageIssue> issues) {
        this.source = source;
        this.issues = issues;
    }

    /** Adds to the issues whatever is wrong. If it adds any, the result is null or incomplete. */
    static LabResults read(Message parsed, Hl7Properties.Source source, List<MessageIssue> issues) throws HL7Exception {
        if (!(parsed instanceof ORU_R01 message)) {
            issues.add(MessageIssue.error(UNSUPPORTED, "MSH-9", "The message structure must be ORU_R01"));
            return null;
        }
        // The library puts a segment that it did not expect wherever it happens to be, and all that follow may
        // be lost with it. Other problems would then only be consequences of this one.
        if (hasMisplacedSegment(message)) {
            issues.add(MessageIssue.error(UNREADABLE, "MSH",
                    "The segments are not in the order that HL7 defines for this message"));
            return null;
        }
        return new LabResultsReader(source, issues).read(message);
    }

    private LabResults read(ORU_R01 message) throws HL7Exception {
        if (!message.getDSC().isEmpty() || value(message.getMSH().getContinuationPointer().getValue()) != null) {
            issues.add(MessageIssue.error(UNSUPPORTED, "MSH-14",
                    "The results are divided over several messages, which is not supported"));
        }
        if (message.getPATIENT_RESULTReps() > 1) {
            issues.add(MessageIssue.error(AMBIGUOUS_PATIENT, "PID",
                    "There is more than one patient segment. Each patient needs a message of their own"));
        }
        ORU_R01_PATIENT patient = message.getPATIENT_RESULT().getPATIENT();
        warnAboutNotes(patient.getNTEAll(), "PID", "the patient");
        var recordNumber = PatientReader.readMedicalRecordNumber(patient.getPID(), source, issues);
        var orders = new ArrayList<LabOrder>();
        int number = 0;
        for (var patientResult : message.getPATIENT_RESULTAll()) {
            for (ORU_R01_ORDER_OBSERVATION order : patientResult.getORDER_OBSERVATIONAll()) {
                orders.add(readOrder(order, "OBR[" + ++number + "]"));
            }
        }
        if (orders.isEmpty()) {
            issues.add(MessageIssue.error(MISSING_VALUE, "OBR", "There is no order (OBR segment)"));
        }
        return issues.isEmpty()
                ? new LabResults(recordNumber, PatientReader.readBirthDate(patient.getPID()),
                        readVisitNumber(patient), orders, source.timeZone(), warnings)
                : null;
    }

    private LabOrder readOrder(ORU_R01_ORDER_OBSERVATION order, String location) throws HL7Exception {
        var segment = new SegmentReader(order.getOBR(), location, source, issues, warnings);
        if (order.getOBR().isEmpty()) {
            issues.add(MessageIssue.error(MISSING_VALUE, location, "The order has no OBR segment"));
            // So that the segments of the next order still get the right numbers.
            observations += order.getOBSERVATIONReps();
            return null;
        }
        warnAboutNotes(order.getNTEAll(), location, "this order");
        OrderNumber orderNumber = readOrderNumber(
                segment, new SegmentReader(order.getORC(), location, source, issues, warnings));
        char escape = EncodingCharacters.getInstance(order.getMessage()).getEscapeCharacter();
        var results = new ObservationReader(orderNumber.identifier(), orderNumber.resultSystem(), escape, issues);
        for (ORU_R01_OBSERVATION observation : order.getOBSERVATIONAll()) {
            var result = new SegmentReader(
                    observation.getOBX(), "OBX[" + ++observations + "]", source, issues, warnings);
            results.read(result);
            warnAboutNotes(observation.getNTEAll(), result.location(), "this result");
        }
        for (ORU_R01_SPECIMEN specimen : order.getSPECIMENAll()) {
            for (int i = 0; i < specimen.getOBXReps(); i++) {
                issues.add(MessageIssue.error(UNSUPPORTED, "OBX[" + ++observations + "]",
                        "An observation after an SPM segment is about the specimen, which is not supported. "
                                + "Results must come before the SPM segment"));
            }
        }
        String status = segment.requiredField(STATUS);
        if (status == null) {
            segment.error(MISSING_VALUE, STATUS, "The status of the results is missing");
        }
        CodedText service = segment.coded(SERVICE);
        if (service == null) {
            segment.error(MISSING_VALUE, SERVICE, "There is no code or text that says what was ordered");
        }
        return new LabOrder(
                location,
                orderNumber.identifier(),
                service,
                segment.field(OBSERVED_FROM),
                segment.field(OBSERVED_UNTIL),
                segment.field(REPORTED_AT),
                segment.field(SERVICE_SECTION),
                status,
                results.results());
    }

    /**
     * @param identifier   null if there is an issue
     * @param resultSystem the system for the identifiers of this order's results, null in the same case
     */
    private record OrderNumber(AssignedIdentifier identifier, String resultSystem) {
    }

    /** The number may be in OBR-3, in ORC-3 or in both, but then it must be the same. */
    private OrderNumber readOrderNumber(SegmentReader obr, SegmentReader orc) throws HL7Exception {
        var none = new OrderNumber(null, null);
        List<String> inOrder = obr.single(FILLER_ORDER_NUMBER);
        List<String> inCommonOrder = orc.single(FILLER_ORDER_NUMBER);
        if (disagree(inOrder, inCommonOrder, 0) || disagree(inOrder, inCommonOrder, 1)) {
            obr.error(INVALID_VALUE, FILLER_ORDER_NUMBER, "The filler order numbers in OBR-3 and ORC-3 are different");
            return none;
        }
        String number = either(inOrder, inCommonOrder, 0);
        String authority = either(inOrder, inCommonOrder, 1);
        if (number == null) {
            obr.error(MISSING_VALUE, FILLER_ORDER_NUMBER, "The filler order number is missing");
            return none;
        }
        var identifier = Fields.assigned(authority, number, source.fillerOrderSystems()).orElse(null);
        String resultSystem = authority == null ? null : source.resultSystems().get(authority);
        if (identifier == null || resultSystem == null) {
            obr.error(UNKNOWN_AUTHORITY, FILLER_ORDER_NUMBER,
                    "The filler order number has no assigning authority that is configured for this source");
            return none;
        }
        if (number.length() > ObservationReader.LONGEST_IDENTIFIER) {
            obr.error(INVALID_VALUE, FILLER_ORDER_NUMBER, "The filler order number is too long");
            return none;
        }
        if (!orderNumbers.add(identifier)) {
            obr.error(INVALID_VALUE, FILLER_ORDER_NUMBER,
                    "An earlier order in this message has the same filler order number");
        }
        return new OrderNumber(identifier, resultSystem);
    }

    private static boolean disagree(List<String> one, List<String> other, int component) {
        String first = value(part(one, component));
        String second = value(part(other, component));
        return first != null && second != null && !first.equals(second);
    }

    private static String either(List<String> one, List<String> other, int component) {
        String first = value(part(one, component));
        return first != null ? first : value(part(other, component));
    }

    /** A result is worth having without its visit, so a visit number that we cannot use is only a warning. */
    private AssignedIdentifier readVisitNumber(ORU_R01_PATIENT patient) {
        CX visitNumber = patient.getVISIT().getPV1().getVisitNumber();
        if (value(visitNumber.getIDNumber().getValue()) == null) {
            return null;
        }
        Optional<AssignedIdentifier> assigned = Fields.assigned(visitNumber, source.visitNumberSystems());
        if (assigned.isEmpty()) {
            warnings.add(MessageIssue.warning(UNKNOWN_AUTHORITY, "PV1-19",
                    "The visit number has no assigning authority that is configured for this source, "
                            + "so the results were not linked to a visit"));
        }
        return assigned.orElse(null);
    }

    /** Laboratories use notes for remarks such as "specimen hemolyzed", so dropping one must not go unnoticed. */
    private void warnAboutNotes(List<NTE> notes, String location, String subject) {
        boolean hasText = notes.stream()
                .flatMap(note -> Arrays.stream(note.getComment()))
                .anyMatch(comment -> value(comment.getValue()) != null);
        if (hasText) {
            warnings.add(MessageIssue.warning(UNSUPPORTED, location,
                    "The notes (NTE) about " + subject + " were left out. They may change what a result means"));
        }
    }

    /** Local segments, whose names start with Z, may be anywhere. */
    private static boolean hasMisplacedSegment(AbstractGroup group) throws HL7Exception {
        if (group.getNonStandardNames().stream().anyMatch(name -> !name.startsWith("Z"))) {
            return true;
        }
        for (String name : group.getNames()) {
            for (Structure structure : group.getAll(name)) {
                if (structure instanceof AbstractGroup inner && hasMisplacedSegment(inner)) {
                    return true;
                }
            }
        }
        return false;
    }
}
