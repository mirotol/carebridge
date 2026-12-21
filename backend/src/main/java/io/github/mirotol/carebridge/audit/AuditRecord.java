package io.github.mirotol.carebridge.audit;

import java.util.Collection;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * An entry to be added. Made only by the methods below, so that what lands in {@code detail} is always text that
 * CareBridge chose, never something a person typed or a message contained.
 */
public record AuditRecord(
        AuditEvent event,
        Actor actor,
        UUID messageId,
        String patientId,
        String subject,
        String detail,
        Integer found,
        Boolean foundMore) {

    public AuditRecord {
        Objects.requireNonNull(event);
        Objects.requireNonNull(actor);
    }

    /** For an event that concerns nothing in particular, such as a login. */
    public static AuditRecord of(AuditEvent event, Actor actor) {
        return new AuditRecord(event, actor, null, null, null, null, null, null);
    }

    public static AuditRecord aboutMessage(AuditEvent event, Actor actor, UUID messageId) {
        return new AuditRecord(event, actor, Objects.requireNonNull(messageId), null, null, null, null, null);
    }

    /** @param patientId the FHIR server's ID of the patient, never a record number */
    public static AuditRecord aboutPatient(AuditEvent event, Actor actor, String patientId) {
        return new AuditRecord(event, actor, null, Objects.requireNonNull(patientId), null, null, null, null);
    }

    /**
     * A supervisor approved an update with another birth date. Names the message and the patient, never a birth date.
     *
     * @param patientId the FHIR server's ID of the patient whose birth date the update replaces
     */
    public static AuditRecord birthDateApproved(Actor actor, UUID messageId, String patientId) {
        return new AuditRecord(AuditEvent.BIRTH_DATE_APPROVED, actor, Objects.requireNonNull(messageId),
                Objects.requireNonNull(patientId), null, null, null, null);
    }

    /** The patients who have the record number of a message: how many, not who. */
    public static AuditRecord patientsOfMessage(Actor actor, UUID messageId, int found) {
        return new AuditRecord(AuditEvent.MESSAGE_PATIENTS_FOUND, actor, Objects.requireNonNull(messageId), null,
                null, null, found, false);
    }

    /** @param more whether the search found more patients than it showed */
    public static AuditRecord patientSearch(Actor actor, SearchField field, int found, boolean more) {
        return new AuditRecord(AuditEvent.PATIENTS_SEARCHED, actor, null, null, null, field.words(), found, more);
    }

    public static AuditRecord refusedMessage(Actor actor, Refusal refusal) {
        return new AuditRecord(AuditEvent.MESSAGE_REFUSED, actor, null, null, null, refusal.words(), null, null);
    }

    /**
     * A command of the jar that created or changed a user or a sender token.
     *
     * @param subject the user name or the name of the token, which the command has checked
     */
    public static AuditRecord command(AuditEvent event, String subject) {
        return new AuditRecord(event, Actor.commandLine(), null, null, Objects.requireNonNull(subject), null, null,
                null);
    }

    /** @param role the role that the new user got, OPERATOR or SUPERVISOR */
    public static AuditRecord userCreated(String userName, Enum<?> role) {
        return command(AuditEvent.USER_CREATED, userName).withDetail("role " + role.name());
    }

    /** @param sources the names of configured sources, which the command has checked */
    public static AuditRecord senderTokenCreated(String tokenName, Collection<String> sources) {
        return command(AuditEvent.SENDER_TOKEN_CREATED, tokenName)
                .withDetail("for " + sources.stream().sorted().collect(Collectors.joining(", ")));
    }

    private AuditRecord withDetail(String text) {
        return new AuditRecord(event, actor, messageId, patientId, subject, text, found, foundMore);
    }
}
