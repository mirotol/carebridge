package io.github.mirotol.carebridge.audit;

import java.time.Instant;
import java.util.UUID;

/**
 * An entry as the audit page shows it.
 *
 * @param actorName  null if the actor is unknown
 * @param messageId  the message it concerns, or null
 * @param patientId  the FHIR server's ID of the patient it concerns, or null
 * @param subject    the user or sender token that a command created or changed, or null
 * @param detail     a few words that CareBridge wrote, such as which field a search used, or null
 * @param found      how many patients a search or lookup found, or null
 * @param foundMore  whether the search found more than it showed, or null
 */
public record AuditEntry(
        long id,
        Instant occurredAt,
        AuditEvent event,
        ActorType actorType,
        String actorName,
        UUID messageId,
        String patientId,
        String subject,
        String detail,
        Integer found,
        Boolean foundMore) {
}
