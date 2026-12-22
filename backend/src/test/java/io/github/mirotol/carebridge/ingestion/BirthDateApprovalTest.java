package io.github.mirotol.carebridge.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionOperations;

import io.github.mirotol.carebridge.audit.Actor;
import io.github.mirotol.carebridge.audit.AuditRecord;
import io.github.mirotol.carebridge.audit.AuditUnavailableException;
import io.github.mirotol.carebridge.audit.TestAuditTrail;
import io.github.mirotol.carebridge.fhir.PatientDirectory;
import io.github.mirotol.carebridge.fhir.PatientMatches;
import io.github.mirotol.carebridge.fhir.PatientSummary;
import io.github.mirotol.carebridge.messaging.Claim;
import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageIssue.Code;
import io.github.mirotol.carebridge.messaging.MessageStatus;
import io.github.mirotol.carebridge.messaging.MessageStore;
import io.github.mirotol.carebridge.messaging.MessageType;
import io.github.mirotol.carebridge.messaging.RestartRefusedException;

class BirthDateApprovalTest {

    private static final UUID ID = UUID.randomUUID();

    /** As the admission writer reports it. */
    private static final MessageIssue OTHER_BIRTH_DATE = MessageIssue.error(Code.AMBIGUOUS_PATIENT, "PID-7",
            "The patient with this medical record number has another birth date");
    private static final MessageIssue WARNING =
            MessageIssue.warning(Code.SUPERSEDED, "PV1", "A newer message has already written this visit");
    private static final Actor SUPERVISOR = Actor.user("sam");
    private static final Claim CLAIM = new Claim(ID, 2, 1, Instant.EPOCH, new byte[0], true);

    private final MessageStore messages = mock();
    private final MessageProcessor processor = mock();
    private final PatientDirectory patients = mock();
    private final TestAuditTrail.InMemory audit = new TestAuditTrail.InMemory();
    private final BirthDateApproval approval = new BirthDateApproval(messages, processor, patients, audit,
            TransactionOperations.withoutTransaction(), new RetryProperties(Duration.ofSeconds(1),
                    Duration.ofMinutes(15), Duration.ofSeconds(10), Duration.ofMinutes(15), 100));

    @Test
    void approvesAnUpdateRejectedForItsBirthDateAlone() {
        assertThat(BirthDateApproval.refusalOf(update(MessageStatus.REJECTED, OTHER_BIRTH_DATE))).isEmpty();
        // A warning is no reason to refuse.
        assertThat(BirthDateApproval.refusalOf(update(MessageStatus.REJECTED, WARNING, OTHER_BIRTH_DATE))).isEmpty();
    }

    @Test
    void refusesEveryOtherMessage() {
        assertThat(BirthDateApproval.refusalOf(update(MessageStatus.FAILED, OTHER_BIRTH_DATE)))
                .hasValue("Only a rejected message can be approved");
        assertThat(BirthDateApproval.refusalOf(update(MessageStatus.SUCCEEDED)))
                .hasValue("Only a rejected message can be approved");
        assertThat(BirthDateApproval.refusalOf(message(MessageType.ADMISSION, MessageStatus.REJECTED, OTHER_BIRTH_DATE)))
                .hasValueSatisfying(reason -> assertThat(reason).startsWith("Only a patient update (ADT^A08)"));
        assertThat(BirthDateApproval.refusalOf(
                message(MessageType.DISCHARGE_CANCELLED, MessageStatus.REJECTED, OTHER_BIRTH_DATE))).isPresent();
        assertThat(BirthDateApproval.refusalOf(
                message(MessageType.ADMISSION_CANCELLED, MessageStatus.REJECTED, OTHER_BIRTH_DATE))).isPresent();
        assertThat(BirthDateApproval.refusalOf(
                message(MessageType.LAB_RESULTS, MessageStatus.REJECTED, OTHER_BIRTH_DATE))).isPresent();
        var retired = MessageIssue.warning(Code.RETIRED_NUMBER, "PID-3", "A merge has retired this number");
        assertThat(BirthDateApproval.refusalOf(update(MessageStatus.REJECTED, retired, OTHER_BIRTH_DATE)))
                .hasValueSatisfying(reason -> assertThat(reason).startsWith("A merge has retired"));
        var otherProblem = MessageIssue.error(Code.AMBIGUOUS_VISIT, "PV1-19", "The visit belongs to another patient");
        assertThat(BirthDateApproval.refusalOf(update(MessageStatus.REJECTED, OTHER_BIRTH_DATE, otherProblem)))
                .hasValue("Only an update that was rejected for its birth date alone can be approved");
        assertThat(BirthDateApproval.refusalOf(update(MessageStatus.REJECTED, otherProblem))).isPresent();
    }

    @Test
    void recordsWhoApprovedWhichMessageForWhichPatientBeforeTheAttempt() {
        canBeApproved();
        when(processor.process(CLAIM)).thenAnswer(invocation -> {
            assertThat(audit.recorded()).containsExactly(AuditRecord.birthDateApproved(SUPERVISOR, ID, "1000"));
            return update(MessageStatus.SUCCEEDED);
        });

        assertThat(approval.approve(ID, SUPERVISOR)).map(InboundMessage::status).hasValue(MessageStatus.SUCCEEDED);
        verify(messages).claimForApproval(eq(ID), any(), eq("patient https://a.example/mrn|1"), eq("sam"), any());
    }

    /** Fail closed: without an entry, nothing is written. In the application, the claim is rolled back with it. */
    @Test
    void makesNoAttemptIfTheApprovalCannotBeRecorded() {
        canBeApproved();
        audit.breakIt();

        assertThatThrownBy(() -> approval.approve(ID, SUPERVISOR)).isInstanceOf(AuditUnavailableException.class);
        verify(processor, never()).process(any());
    }

    @Test
    void refusesWithoutAskingTheFhirServerOrRecordingAnything() {
        when(messages.find(ID)).thenReturn(Optional.of(message(MessageType.ADMISSION, MessageStatus.REJECTED,
                OTHER_BIRTH_DATE)));

        assertThatThrownBy(() -> approval.approve(ID, SUPERVISOR)).isInstanceOf(RestartRefusedException.class);
        verifyNoInteractions(patients, processor);
        assertThat(audit.recorded()).isEmpty();
    }

    /** Then it is not clear whose birth date the update would replace. */
    @Test
    void refusesUnlessExactlyOnePatientHasTheRecordNumber() {
        canBeApproved();
        when(patients.findByIdentifier(any())).thenReturn(new PatientMatches(List.of(patient(), patient()), false));

        assertThatThrownBy(() -> approval.approve(ID, SUPERVISOR))
                .isInstanceOf(RestartRefusedException.class)
                .hasMessageStartingWith("The FHIR server no longer has exactly one patient");
        verifyNoInteractions(processor);
        assertThat(audit.recorded()).isEmpty();
    }

    @Test
    void doesNotKnowTheMessage() {
        when(messages.find(ID)).thenReturn(Optional.empty());

        assertThat(approval.approve(ID, SUPERVISOR)).isEmpty();
        assertThat(audit.recorded()).isEmpty();
    }

    private void canBeApproved() {
        when(messages.find(ID)).thenReturn(Optional.of(update(MessageStatus.REJECTED, OTHER_BIRTH_DATE)));
        when(messages.findPatientKey(ID)).thenReturn(Optional.of("https://a.example/mrn|1"));
        when(patients.findByIdentifier(any())).thenReturn(new PatientMatches(List.of(patient()), false));
        when(messages.claimForApproval(eq(ID), any(), any(), any(), any())).thenReturn(Optional.of(CLAIM));
    }

    private static PatientSummary patient() {
        return new PatientSummary("1000", null, null, null, List.of(), List.of(), false, List.of());
    }

    private static InboundMessage update(MessageStatus status, MessageIssue... issues) {
        return message(MessageType.PATIENT_UPDATE, status, issues);
    }

    private static InboundMessage message(MessageType type, MessageStatus status, MessageIssue... issues) {
        return new InboundMessage(ID, status, Instant.EPOCH, type, "hospital-a", "MSG1", null, List.of(issues));
    }
}
