package io.github.mirotol.carebridge.hl7;

import static io.github.mirotol.carebridge.hl7.Fields.value;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.INVALID_VALUE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.MISSING_VALUE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNREADABLE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNSUPPORTED;

import java.util.List;

import ca.uhn.hl7v2.HL7Exception;
import ca.uhn.hl7v2.model.Message;
import ca.uhn.hl7v2.model.v251.message.ADT_A39;
import ca.uhn.hl7v2.model.v251.segment.MRG;
import ca.uhn.hl7v2.model.v251.segment.PID;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/**
 * Reads which two record numbers a merge is about. A wrong merge puts the data of two people into one record, and
 * nobody can simply undo it, so whatever leaves a doubt is an issue.
 */
final class PatientMergeReader {

    private PatientMergeReader() {
    }

    /** Adds to the issues whatever is wrong. If it adds any, the result is null or incomplete. */
    static PatientMerge read(Message parsed, Hl7Properties.Source source, List<MessageIssue> issues)
            throws HL7Exception {
        if (!(parsed instanceof ADT_A39 message)) {
            issues.add(MessageIssue.error(UNSUPPORTED, "MSH-9", "The message structure must be ADT_A39"));
            return null;
        }
        // The library would drop a second MRG segment without a word.
        if (LabResultsReader.hasMisplacedSegment(message)) {
            issues.add(MessageIssue.error(UNREADABLE, "MSH",
                    "The segments are not in the order that HL7 defines for this message"));
            return null;
        }
        if (message.getPATIENTReps() > 1) {
            issues.add(MessageIssue.error(UNSUPPORTED, "PID",
                    "There is more than one merge in this message. Each needs a message of its own"));
            return null;
        }
        PID patient = message.getPATIENT().getPID();
        MRG merge = message.getPATIENT().getMRG();
        AssignedIdentifier surviving = PatientReader.readMedicalRecordNumber(patient, source, issues);
        AssignedIdentifier retired = readRetiredNumber(merge, source, issues);
        if (surviving != null && surviving.equals(retired)) {
            issues.add(MessageIssue.error(INVALID_VALUE, "MRG-1",
                    "The medical record numbers in PID-3 and MRG-1 are the same, so there is nothing to merge"));
        }
        if (value(merge.getPriorVisitNumber().getIDNumber().getValue()) != null) {
            issues.add(MessageIssue.error(UNSUPPORTED, "MRG-5",
                    "The message also gives a visit another number, which is not supported"));
        }
        return new PatientMerge(
                FieldValue.of(message.getEVN().getRecordedDateTime().getTime().getValue()),
                surviving,
                retired,
                PatientReader.readBirthDate(patient),
                source.timeZone());
    }

    private static AssignedIdentifier readRetiredNumber(
            MRG merge, Hl7Properties.Source source, List<MessageIssue> issues) throws HL7Exception {
        // The library accepts a message without this segment, so its absence is checked here.
        if (merge.isEmpty()) {
            issues.add(MessageIssue.error(MISSING_VALUE, "MRG", "The merge segment is missing"));
            return null;
        }
        return PatientReader.chooseMedicalRecordNumber(merge.getPriorPatientIdentifierList(), "MRG-1", source, issues);
    }
}
