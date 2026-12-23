package io.github.mirotol.carebridge.hl7;

import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.INVALID_VALUE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.MISSING_VALUE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNKNOWN_SOURCE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNREADABLE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNSUPPORTED;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

import ca.uhn.hl7v2.DefaultHapiContext;
import ca.uhn.hl7v2.HL7Exception;
import ca.uhn.hl7v2.HapiContext;
import ca.uhn.hl7v2.model.Message;
import ca.uhn.hl7v2.parser.PipeParser;
import ca.uhn.hl7v2.validation.impl.ValidationContextFactory;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageType;

/**
 * Reads messages in HL7 version 2.5.1. This class does what is the same for every kind of message, and
 * leaves the rest to the reader for that kind. Reports every problem it can find at once, so that a
 * sender does not have to fix and resend one field at a time.
 */
@Component
@EnableConfigurationProperties(Hl7Properties.class)
public class MessageParser {

    /** HL7 allows at most 199 characters in the versions with the longest limit. */
    private static final Pattern USABLE_CONTROL_ID = Pattern.compile("[\\x20-\\x7E]{1,199}");

    private final Hl7Properties properties;

    private final HapiContext hapi = newLibraryContext();

    MessageParser(Hl7Properties properties) {
        this.properties = properties;
    }

    /**
     * The library's validation is off for two reasons. It rejects a whole message for a bad value in a
     * field we never read, and its error texts quote the value, which is patient data.
     *
     * <p>For the same reasons it must not refuse a message over the type of an observation value (OBX-2).
     * A value of a missing or unknown type is read as text, and {@link ObservationReader} reports it.
     */
    private static HapiContext newLibraryContext() {
        var context = new DefaultHapiContext(ValidationContextFactory.noValidation());
        context.getParserConfiguration().setDefaultObx2Type(ObservationReader.MISSING_TYPE);
        context.getParserConfiguration().setInvalidObx2Type("ST");
        return context;
    }

    /** Every system that may send messages. */
    public List<ConfiguredSource> sources() {
        return properties.sources().entrySet().stream()
                .map(source -> new ConfiguredSource(source.getKey(), source.getValue().silenceLimit()))
                .toList();
    }

    /**
     * The configured source that the message names in MSH-3 and MSH-4, found as {@link #parse} finds it, so that
     * whoever checks a sender agrees with the source that event order and control IDs are kept by. Nothing if the
     * message has no MSH segment or names no configured source.
     */
    public Optional<String> sourceOf(byte[] payload) {
        return MessageHeader.read(payload)
                .flatMap(header -> properties.findSource(header.sendingApplication(), header.sendingFacility()))
                .map(Map.Entry::getKey);
    }

    public ParsedMessage parse(byte[] payload) {
        var issues = new ArrayList<MessageIssue>();
        var header = MessageHeader.read(payload).orElse(null);
        if (header == null) {
            issues.add(MessageIssue.error(UNREADABLE, "MSH", "The message does not start with an MSH segment"));
            return new ParsedMessage(null, null, null, issues);
        }

        var source = properties.findSource(header.sendingApplication(), header.sendingFacility()).orElse(null);
        String sourceName = source == null ? null : source.getKey();
        String controlId = readControlId(header, issues);
        if (source == null) {
            issues.add(MessageIssue.error(UNKNOWN_SOURCE, "MSH-3",
                    "The sending application (MSH-3) and facility (MSH-4) are not a configured source"));
        }

        MessageType type = readType(header, issues);
        checkProcessingId(header, issues);
        checkAcknowledgmentMode(header, issues);
        String text = readText(payload, header, issues);
        MessageContent content = null;
        if (type != null && text != null && source != null) {
            content = readContent(type, text, source.getValue(), issues);
        }
        return new ParsedMessage(sourceName, controlId, issues.isEmpty() ? content : null, issues);
    }

    private static String readControlId(MessageHeader header, List<MessageIssue> issues) {
        if (header.controlId().isEmpty() || header.controlId().equals(Fields.DELETED)) {
            issues.add(MessageIssue.error(MISSING_VALUE, "MSH-10", "The message control ID is missing"));
            return null;
        }
        if (!USABLE_CONTROL_ID.matcher(header.controlId()).matches()) {
            issues.add(MessageIssue.error(INVALID_VALUE, "MSH-10",
                    "The message control ID must be 1 to 199 printable ASCII characters"));
            return null;
        }
        return header.controlId();
    }

    private static MessageType readType(MessageHeader header, List<MessageIssue> issues) {
        MessageType type = MessageTypes.of(header).orElse(null);
        if (type == null) {
            issues.add(MessageIssue.error(UNSUPPORTED, "MSH-9",
                    "Only ADT^A01, ADT^A03, ADT^A08, ADT^A11, ADT^A13, ADT^A40 and ORU^R01 messages are "
                            + "supported"));
        }
        return type;
    }

    /**
     * Keeps messages for training or debugging out of the real records, and real ones out of a training system.
     * Version 2.5.1 requires this check in section 2.9.2.1. Like the one below, it has to hold for later attempts
     * too, so it is made here.
     */
    private void checkProcessingId(MessageHeader header, List<MessageIssue> issues) {
        String processingId = Fields.value(header.processingId());
        if (processingId == null) {
            issues.add(MessageIssue.error(MISSING_VALUE, "MSH-11",
                    "The processing ID is missing. This installation accepts only " + properties.processingId()));
        } else if (!processingId.equals(properties.processingId())) {
            issues.add(MessageIssue.error(UNSUPPORTED, "MSH-11",
                    "This installation accepts only the processing ID " + properties.processingId()));
        }
    }

    /**
     * In enhanced mode the sender expects other answers than the ones we give, so it could wait for one that
     * never comes. NE with AL is the original mode in the words of the enhanced one (v2.5.1, section 2.9.3.3).
     *
     * <p>This is checked here and not where messages arrive, because a later attempt starts from the stored
     * bytes alone. It must not use a message that its sender was told is refused.
     */
    private static void checkAcknowledgmentMode(MessageHeader header, List<MessageIssue> issues) {
        String accept = Fields.value(header.acceptAcknowledgment());
        String application = Fields.value(header.applicationAcknowledgment());
        boolean original = accept == null && application == null
                || "NE".equals(accept) && "AL".equals(application);
        if (!original) {
            issues.add(MessageIssue.error(UNSUPPORTED, "MSH-15", "Enhanced acknowledgment mode is not supported. "
                    + "MSH-15 and MSH-16 must both be empty, or NE and AL"));
        }
    }

    /** Returns the decoded message, or null if it is not one that we can read. */
    private static String readText(byte[] payload, MessageHeader header, List<MessageIssue> issues) {
        int before = issues.size();
        if (!header.version().equals("2.5.1")) {
            issues.add(MessageIssue.error(UNSUPPORTED, "MSH-12", "Only HL7 version 2.5.1 is supported"));
        }
        for (byte b : payload) {
            if (b == '\n') {
                issues.add(MessageIssue.error(UNREADABLE, "MSH",
                        "Segments must end with a carriage return only, but the message contains line feeds"));
                break;
            }
        }
        Charset characterSet = header.charset().orElse(null);
        if (characterSet == null) {
            issues.add(MessageIssue.error(UNSUPPORTED, "MSH-18",
                    "The character set must be empty, ASCII, UNICODE UTF-8 or 8859/1"));
            return null;
        }
        try {
            // A new decoder fails on invalid bytes, where new String(...) would replace them silently.
            String text = characterSet.newDecoder().decode(ByteBuffer.wrap(payload)).toString();
            return issues.size() == before ? text : null;
        } catch (CharacterCodingException e) {
            issues.add(MessageIssue.error(UNREADABLE, "MSH-18",
                    "The message contains bytes that are not valid in its character set"));
            return null;
        }
    }

    private MessageContent readContent(
            MessageType type, String text, Hl7Properties.Source source, List<MessageIssue> issues) {
        try {
            Message message = new PipeParser(hapi).parse(text);
            return switch (type) {
                case ADMISSION, PATIENT_UPDATE, DISCHARGE, DISCHARGE_CANCELLED, ADMISSION_CANCELLED ->
                        AdmissionReader.read(message, type, source, issues);
                case PATIENT_MERGE -> PatientMergeReader.read(message, source, issues);
                case LAB_RESULTS -> LabResultsReader.read(message, source, issues);
            };
        } catch (HL7Exception e) {
            // The exception is dropped on purpose: its text can quote the message.
            issues.add(MessageIssue.error(UNREADABLE, "MSH", "The message could not be read as HL7 v2"));
            return null;
        }
    }
}
