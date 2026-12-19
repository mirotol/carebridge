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
import io.github.mirotol.carebridge.messaging.MessageStore;

/** Accepts HL7 v2 messages over HTTP. */
@RestController
class Hl7HttpController {

    /** Far above a normal admission message, and low enough that a sender cannot exhaust memory. */
    static final int MAX_MESSAGE_BYTES = 256 * 1024;

    private final MessageStore messages;

    Hl7HttpController(MessageStore messages) {
        this.messages = messages;
    }

    /**
     * Saves the message and answers 202: we have it, but nothing has been processed. Reads the raw
     * stream so that the body is stored unchanged and never held in memory beyond the limit.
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
        InboundMessage saved = messages.save(payload);
        return ResponseEntity.accepted()
                .location(URI.create("/api/messages/" + saved.id()))
                .body(saved);
    }
}
