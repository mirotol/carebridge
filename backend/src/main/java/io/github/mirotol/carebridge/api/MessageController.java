package io.github.mirotol.carebridge.api;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import io.github.mirotol.carebridge.audit.Actor;
import io.github.mirotol.carebridge.audit.AuditEvent;
import io.github.mirotol.carebridge.audit.AuditRecord;
import io.github.mirotol.carebridge.audit.AuditTrail;
import io.github.mirotol.carebridge.fhir.PatientDirectory;
import io.github.mirotol.carebridge.fhir.PatientIdentifier;
import io.github.mirotol.carebridge.fhir.PatientMatches;
import io.github.mirotol.carebridge.fhir.PatientSummary;
import io.github.mirotol.carebridge.hl7.MessageText;
import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageCursor;
import io.github.mirotol.carebridge.messaging.MessageFilter;
import io.github.mirotol.carebridge.messaging.MessageFilter.Sender;
import io.github.mirotol.carebridge.messaging.MessagePage;
import io.github.mirotol.carebridge.messaging.MessageStatus;
import io.github.mirotol.carebridge.messaging.MessageStore;
import io.github.mirotol.carebridge.messaging.ProcessingAttempt;

@RestController
class MessageController {

    private static final String DEFAULT_PAGE_SIZE = "50";
    private static final int MAX_PAGE_SIZE = 100;
    private static final MediaType PLAIN_TEXT = new MediaType(MediaType.TEXT_PLAIN, StandardCharsets.UTF_8);

    private final MessageStore messages;
    private final PatientDirectory patients;
    private final AuditTrail audit;

    MessageController(MessageStore messages, PatientDirectory patients, AuditTrail audit) {
        this.messages = messages;
        this.patients = patients;
        this.audit = audit;
    }

    /**
     * Filters add up: with a status and {@code withWarnings}, a message has to match both.
     *
     * @param source        the name of a source in the settings
     * @param unknownSource whether to list only messages that name no configured source
     */
    @GetMapping("/api/messages")
    MessagePage findPage(
            @RequestParam(name = "status", defaultValue = "") List<MessageStatus> statuses,
            @RequestParam(defaultValue = "false") boolean withWarnings,
            @RequestParam(required = false) String source,
            @RequestParam(defaultValue = "false") boolean unknownSource,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = DEFAULT_PAGE_SIZE) int size) {
        // Spring turns an empty name in a list, as in "FAILED,", into null.
        if (statuses.stream().anyMatch(Objects::isNull)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A status is empty");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The size must be 1 to " + MAX_PAGE_SIZE);
        }
        var filter = new MessageFilter(Set.copyOf(statuses), withWarnings, sender(source, unknownSource));
        return messages.findPage(filter, cursor == null ? null : parse(cursor), size);
    }

    private static Sender sender(String source, boolean unknown) {
        boolean isNamed = source != null && !source.isBlank();
        if (isNamed && unknown) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Choose either a source or the unknown ones, not both");
        }
        if (unknown) {
            return new Sender.Unknown();
        }
        return isNamed ? new Sender.Source(source.strip()) : new Sender.Anybody();
    }

    @GetMapping("/api/messages/{id}")
    InboundMessage find(@PathVariable UUID id) {
        return messages.find(id).orElseThrow(MessageController::unknownMessage);
    }

    @GetMapping("/api/messages/{id}/attempts")
    List<ProcessingAttempt> findAttempts(@PathVariable UUID id) {
        find(id);
        return messages.findAttempts(id);
    }

    /**
     * Contains patient data, like the answers about patients, so no browser or proxy may keep a copy. Shown only once
     * it is in the audit trail.
     */
    @GetMapping("/api/messages/{id}/payload")
    ResponseEntity<String> findPayload(@PathVariable UUID id, Actor actor) {
        byte[] payload = messages.findPayload(id).orElseThrow(MessageController::unknownMessage);
        audit.record(AuditRecord.aboutMessage(AuditEvent.ORIGINAL_MESSAGE_VIEWED, actor, id));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .contentType(PLAIN_TEXT)
                .body(MessageText.decode(payload));
    }

    /**
     * Everybody on the FHIR server who has the record number in the message, or the number that has replaced it in a
     * merge. That can be several people, which is a reason to reject a message, or nobody, for example if it has not
     * been written yet. Shown only once the audit trail has how many were found.
     */
    @GetMapping("/api/messages/{id}/patients")
    ResponseEntity<List<PatientSummary>> findPatients(@PathVariable UUID id, Actor actor) {
        find(id);
        List<PatientSummary> found = messages.findPatientKey(id)
                .map(PatientIdentifier::parse)
                .map(patients::findByIdentifier)
                .map(PatientMatches::patients)
                .orElse(List.of());
        audit.record(AuditRecord.patientsOfMessage(actor, id, found.size()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(found);
    }

    private static MessageCursor parse(String cursor) {
        try {
            return MessageCursor.parse(cursor);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The cursor must come from an earlier page", e);
        }
    }

    private static ResponseStatusException unknownMessage() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "No message has this ID");
    }
}
