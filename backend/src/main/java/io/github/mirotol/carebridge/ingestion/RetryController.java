package io.github.mirotol.carebridge.ingestion;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import io.github.mirotol.carebridge.audit.Actor;
import io.github.mirotol.carebridge.audit.AuditEvent;
import io.github.mirotol.carebridge.audit.AuditRecord;
import io.github.mirotol.carebridge.audit.AuditTrail;
import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageStore;
import io.github.mirotol.carebridge.messaging.RestartRefusedException;

/** Lets a person restart a message that CareBridge has given up on. */
@RestController
class RetryController {

    private final MessageIntake intake;
    private final MessageStore messages;
    private final AuditTrail audit;

    RetryController(MessageIntake intake, MessageStore messages, AuditTrail audit) {
        this.intake = intake;
        this.messages = messages;
        this.audit = audit;
    }

    /**
     * Makes one attempt at once. The status of the returned message tells how it went. Recorded first, and not tried
     * if that fails: the attempts of a message say what was tried, and the audit trail who asked for it.
     */
    @PostMapping("/api/messages/{id}/retry")
    InboundMessage retry(@PathVariable UUID id, Actor actor) {
        if (messages.find(id).isEmpty()) {
            throw unknownMessage();
        }
        audit.record(AuditRecord.aboutMessage(AuditEvent.RETRY_REQUESTED, actor, id));
        return intake.retry(id).orElseThrow(RetryController::unknownMessage);
    }

    private static ResponseStatusException unknownMessage() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "No message has this ID");
    }

    @ExceptionHandler
    ProblemDetail refused(RestartRefusedException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }
}
