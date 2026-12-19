package io.github.mirotol.carebridge.ingestion;

import java.util.List;

import org.springframework.stereotype.Service;

import io.github.mirotol.carebridge.hl7.AdmissionParser;
import io.github.mirotol.carebridge.hl7.ParsedMessage;
import io.github.mirotol.carebridge.mapping.AdmissionMapper;
import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageStore;

/** What happens to a message once a transport has delivered it. */
@Service
class MessageIntake {

    private final MessageStore messages;
    private final AdmissionParser parser;

    MessageIntake(MessageStore messages, AdmissionParser parser) {
        this.messages = messages;
        this.parser = parser;
    }

    /** Saves first, in its own transaction, so that nothing that goes wrong later can lose the message. */
    InboundMessage receive(byte[] payload) {
        InboundMessage saved = messages.save(payload);
        ParsedMessage parsed = parser.parse(payload);
        List<MessageIssue> issues = parsed.admission() == null
                ? parsed.issues()
                : AdmissionMapper.map(parsed.admission()).issues();
        return messages.recordReading(saved.id(), parsed.source(), parsed.controlId(), issues);
    }
}
