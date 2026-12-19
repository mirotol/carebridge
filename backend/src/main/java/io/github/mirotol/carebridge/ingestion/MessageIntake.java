package io.github.mirotol.carebridge.ingestion;

import java.util.List;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import io.github.mirotol.carebridge.fhir.AdmissionWriter;
import io.github.mirotol.carebridge.fhir.FhirServerException;
import io.github.mirotol.carebridge.fhir.InvalidResourceException;
import io.github.mirotol.carebridge.hl7.AdmissionParser;
import io.github.mirotol.carebridge.hl7.ParsedMessage;
import io.github.mirotol.carebridge.mapping.AdmissionChanges;
import io.github.mirotol.carebridge.mapping.AdmissionMapper;
import io.github.mirotol.carebridge.mapping.MappedAdmission;
import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageStatus;
import io.github.mirotol.carebridge.messaging.MessageStore;

/** What happens to a message once a transport has delivered it. */
@Service
class MessageIntake {

    private static final Logger log = LoggerFactory.getLogger(MessageIntake.class);

    private final MessageStore messages;
    private final AdmissionParser parser;
    private final AdmissionWriter writer;

    MessageIntake(MessageStore messages, AdmissionParser parser, AdmissionWriter writer) {
        this.messages = messages;
        this.parser = parser;
        this.writer = writer;
    }

    /**
     * Each step is saved before the next one starts. Whatever goes wrong later, the message is not
     * lost, and simultaneous copies of it are told apart before anything is written to FHIR.
     *
     * <p>A sender that repeats a message gets the first one back, with whatever has become of it, because
     * it probably never saw our first answer.
     */
    InboundMessage receive(byte[] payload) {
        InboundMessage saved = messages.save(payload);
        ParsedMessage parsed = parser.parse(payload);
        if (parsed.admission() == null) {
            return answerTo(
                    messages.recordReading(saved.id(), parsed.source(), parsed.controlId(), parsed.issues()));
        }
        MappedAdmission mapped = AdmissionMapper.map(parsed.admission());
        InboundMessage read =
                messages.recordReading(saved.id(), parsed.source(), parsed.controlId(), mapped.issues());
        return read.status() == MessageStatus.RECEIVED ? write(read, mapped.changes()) : answerTo(read);
    }

    private InboundMessage answerTo(InboundMessage message) {
        if (message.status() != MessageStatus.DUPLICATE) {
            return message;
        }
        log.info("Message {} repeats message {}", message.id(), message.duplicateOf());
        return messages.find(message.duplicateOf()).orElseThrow();
    }

    private InboundMessage write(InboundMessage message, AdmissionChanges changes) {
        try {
            List<MessageIssue> doubts = writer.write(changes);
            return doubts.isEmpty()
                    ? messages.recordOutcome(message.id(), MessageStatus.SUCCEEDED, message.issues())
                    : messages.recordOutcome(message.id(), MessageStatus.REJECTED, withWarnings(message, doubts));
        } catch (FhirServerException | InvalidResourceException e) {
            log.warn("Message {} was not written: {}", message.id(), e.getMessage());
            return messages.recordOutcome(message.id(), MessageStatus.FAILED, withWarnings(message, List.of(
                    MessageIssue.error(MessageIssue.Code.NOT_WRITTEN, null,
                            "The admission could not be written to the FHIR server"))));
        }
    }

    private static List<MessageIssue> withWarnings(InboundMessage message, List<MessageIssue> errors) {
        return Stream.concat(message.issues().stream(), errors.stream()).toList();
    }
}
