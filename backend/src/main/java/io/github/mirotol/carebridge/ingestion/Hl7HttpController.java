package io.github.mirotol.carebridge.ingestion;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import io.github.mirotol.carebridge.audit.Actor;
import io.github.mirotol.carebridge.audit.AuditRecord;
import io.github.mirotol.carebridge.audit.AuditTrail;
import io.github.mirotol.carebridge.audit.Refusal;
import io.github.mirotol.carebridge.hl7.MessageParser;
import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.security.Sender;

/**
 * Accepts HL7 v2 messages over HTTP, from a sender with a token. The token says which sources the sender may send
 * for, and a message that names another source in MSH-3 and MSH-4 is refused without being stored.
 */
@RestController
class Hl7HttpController {

    private static final Logger log = LoggerFactory.getLogger(Hl7HttpController.class);

    private final MessageIntake intake;
    private final MessageParser parser;
    private final AuditTrail audit;

    Hl7HttpController(MessageIntake intake, MessageParser parser, AuditTrail audit) {
        this.intake = intake;
        this.parser = parser;
        this.audit = audit;
    }

    /**
     * Answers with the message record whatever the outcome, because the message is stored either way.
     * A repeated message is answered like the first one.
     * Reads the raw stream so that the body is kept unchanged and never exceeds the limit in memory. The message
     * keeps the name of the sender's token, which says who sent it better than an entry in the audit trail could:
     * it is saved in the same statement, so a stored message always has it.
     */
    @PostMapping(path = "/api/messages/hl7", consumes = "application/hl7-v2")
    ResponseEntity<InboundMessage> receive(Sender sender, InputStream body) throws IOException {
        byte[] payload = body.readNBytes(MessageIntake.MAX_MESSAGE_BYTES + 1);
        if (payload.length == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The message is empty");
        }
        if (payload.length > MessageIntake.MAX_MESSAGE_BYTES) {
            throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE,
                    "The message is larger than " + MessageIntake.MAX_MESSAGE_BYTES + " bytes");
        }
        checkSource(sender, payload);
        InboundMessage message = intake.receive(payload, sender.name());
        return ResponseEntity.status(httpStatus(message))
                .location(URI.create("/api/messages/" + message.id()))
                .body(message);
    }

    /**
     * A sender may send only in the name of its own sources. A message that names none, or has no MSH segment, is
     * refused too: nobody could tell whose it is. Refused before it is stored, so it never reaches event order or
     * the list of messages. The answer names the token's sources, which the sender knows, and nothing from the
     * message.
     */
    private void checkSource(Sender sender, byte[] payload) {
        Optional<String> source = parser.sourceOf(payload);
        if (source.isPresent() && sender.maySendFor(source.get())) {
            return;
        }
        log.warn("Refused a message from sender {}: it does not name a source that the token may send for",
                sender.name());
        try {
            audit.record(AuditRecord.refusedMessage(Actor.sender(sender.name()), Refusal.WRONG_SOURCE));
        } catch (RuntimeException e) {
            // Refused either way. As for the other refusals, a missing entry must not change the answer.
            log.error("Could not add a refused message to the audit trail ({})", e.getClass().getSimpleName());
        }
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN,
                "The token of " + sender.name() + " may send only for " + String.join(", ", sorted(sender))
                        + ". The sending application and facility of this message (MSH-3 and MSH-4) are not one of "
                        + "them");
        var refusal = new ErrorResponseException(HttpStatus.FORBIDDEN, problem, null);
        refusal.getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, Sender.WRONG_SOURCE_CHALLENGE);
        throw refusal;
    }

    private static Iterable<String> sorted(Sender sender) {
        return sender.sources().stream().sorted().toList();
    }

    private static HttpStatus httpStatus(InboundMessage message) {
        return switch (message.status()) {
            // Stored, and from here on our responsibility. The sender need not send it again.
            case RECEIVED, WAITING, RETRY_PENDING -> HttpStatus.ACCEPTED;
            case SUCCEEDED -> HttpStatus.CREATED;
            case REJECTED -> message.duplicateOf() == null ? HttpStatus.UNPROCESSABLE_CONTENT : HttpStatus.CONFLICT;
            case FAILED -> HttpStatus.INTERNAL_SERVER_ERROR;
            case DUPLICATE -> throw new IllegalStateException("A duplicate is answered with the first message");
        };
    }
}
