package io.github.mirotol.carebridge.ingestion;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import io.github.mirotol.carebridge.messaging.InboundMessage;

/** Accepts HL7 v2 messages over HTTP. */
@RestController
class Hl7HttpController {

    /** Far above a normal admission message, and low enough that a sender cannot exhaust memory. */
    static final int MAX_MESSAGE_BYTES = 256 * 1024;

    private final MessageIntake intake;

    Hl7HttpController(MessageIntake intake) {
        this.intake = intake;
    }

    /**
     * Answers with the message record whatever the outcome, because the message is stored either way.
     * A repeated message is answered like the first one.
     * Reads the raw stream so that the body is kept unchanged and never exceeds the limit in memory.
     */
    @PostMapping(path = "/api/messages/hl7", consumes = "application/hl7-v2")
    ResponseEntity<InboundMessage> receive(InputStream body) throws IOException {
        byte[] payload = body.readNBytes(MAX_MESSAGE_BYTES + 1);
        if (payload.length == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The message is empty");
        }
        if (payload.length > MAX_MESSAGE_BYTES) {
            throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE,
                    "The message is larger than " + MAX_MESSAGE_BYTES + " bytes");
        }
        InboundMessage message = intake.receive(payload);
        return ResponseEntity.status(httpStatus(message))
                .location(URI.create("/api/messages/" + message.id()))
                .body(message);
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
