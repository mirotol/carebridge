package io.github.mirotol.carebridge.ingestion;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

import io.github.mirotol.carebridge.audit.Actor;
import io.github.mirotol.carebridge.audit.AuditRecord;
import io.github.mirotol.carebridge.audit.AuditTrail;
import io.github.mirotol.carebridge.fhir.AdmissionWriter;
import io.github.mirotol.carebridge.fhir.PatientDirectory;
import io.github.mirotol.carebridge.fhir.PatientIdentifier;
import io.github.mirotol.carebridge.fhir.PatientSummary;
import io.github.mirotol.carebridge.messaging.Claim;
import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageStatus;
import io.github.mirotol.carebridge.messaging.MessageStore;
import io.github.mirotol.carebridge.messaging.MessageType;
import io.github.mirotol.carebridge.messaging.RestartRefusedException;

/**
 * Lets a supervisor approve a patient update that was rejected only because its birth date contradicts the known
 * one (ADR 23). The approval starts one attempt, which skips that check and no other.
 */
@Service
class BirthDateApproval {

    private final MessageStore messages;
    private final MessageProcessor processor;
    private final PatientDirectory patients;
    private final AuditTrail audit;
    private final TransactionOperations transaction;
    private final RetryProperties retry;

    BirthDateApproval(MessageStore messages, MessageProcessor processor, PatientDirectory patients, AuditTrail audit,
            TransactionOperations transaction, RetryProperties retry) {
        this.messages = messages;
        this.processor = processor;
        this.patients = patients;
        this.audit = audit;
        this.transaction = transaction;
        this.retry = retry;
    }

    /**
     * Makes the approved attempt at once. The status of the returned message tells how it went. Returns nothing if
     * there is no such message.
     *
     * <p>The approval is recorded in the audit trail in the same transaction as the claim of the attempt, before
     * anything is written to the FHIR server. Without the entry there is no attempt. An entry for an attempt that then
     * fails is possible, and its attempts say so.
     *
     * @param supervisor who approves it. The security rules let only supervisors call this
     * @throws RestartRefusedException if the message cannot be approved, or if it could undo a newer message
     */
    Optional<InboundMessage> approve(UUID id, Actor supervisor) {
        Optional<InboundMessage> message = messages.find(id);
        if (message.isEmpty()) {
            return Optional.empty();
        }
        // Checked here first, so that a message that can never be approved costs no search on the FHIR server.
        refuseIfPresent(refusalOf(message.get()));
        String patientKey = messages.findPatientKey(id).orElseThrow(BirthDateApproval::notExactlyOnePatient);
        String patientId = patientOf(patientKey);
        Optional<Claim> claim = transaction.execute(status -> {
            Optional<Claim> claimed = messages.claimForApproval(id, BirthDateApproval::refusalOf,
                    MessageProcessor.patientPart(patientKey), supervisor.name(), retry.lease());
            claimed.ifPresent(ignored -> audit.record(AuditRecord.birthDateApproved(supervisor, id, patientId)));
            return claimed;
        });
        return claim.map(processor::process);
    }

    /** Why a supervisor cannot approve this message, or nothing if they can. */
    static Optional<String> refusalOf(InboundMessage message) {
        if (message.status() != MessageStatus.REJECTED) {
            return Optional.of("Only a rejected message can be approved");
        }
        if (message.type() != MessageType.PATIENT_UPDATE) {
            return Optional.of("Only a patient update (ADT^A08) can be approved. An admission or lab results with "
                    + "another birth date have to be corrected by the system that sent them");
        }
        if (message.issues().stream().anyMatch(issue -> issue.code() == MessageIssue.Code.RETIRED_NUMBER)) {
            return Optional.of("A merge has retired the record number of this message, so what it says about the "
                    + "patient is not used");
        }
        List<MessageIssue> errors = message.issues().stream().filter(MessageIssue::isError).toList();
        if (errors.size() != 1 || !AdmissionWriter.isOtherBirthDate(errors.getFirst())) {
            return Optional.of("Only an update that was rejected for its birth date alone can be approved");
        }
        return Optional.empty();
    }

    /** The FHIR server's ID of the patient whose birth date the update would replace. */
    private String patientOf(String patientKey) {
        List<PatientSummary> found = patients.findByIdentifier(PatientIdentifier.parse(patientKey)).patients();
        if (found.size() != 1) {
            throw notExactlyOnePatient();
        }
        return found.getFirst().resourceId();
    }

    private static RestartRefusedException notExactlyOnePatient() {
        return new RestartRefusedException("The FHIR server no longer has exactly one patient with the record number "
                + "of this message. Find the patient of this message to see who has it");
    }

    private static void refuseIfPresent(Optional<String> refusal) {
        if (refusal.isPresent()) {
            throw new RestartRefusedException(refusal.get());
        }
    }
}
