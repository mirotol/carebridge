package io.github.mirotol.carebridge.hl7;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The fields of the MSH segment that decide whether, and how, the rest can be read. They are read
 * separately because MSH-18 names the character set, which must be known before decoding the message.
 */
record MessageHeader(
        String sendingApplication,
        String sendingFacility,
        String messageType,
        String triggerEvent,
        String controlId,
        String processingId,
        String version,
        String acceptAcknowledgment,
        String applicationAcknowledgment,
        String characterSet) {

    private static final int SHORTEST_HEADER = "MSH|^~\\&".length();

    /** Values of MSH-18. UTF-8 is a safe default, because HL7's own default, ASCII, is a subset of it. */
    private static final Map<String, Charset> CHARACTER_SETS = Map.of(
            "", StandardCharsets.UTF_8,
            "ASCII", StandardCharsets.US_ASCII,
            "UNICODE UTF-8", StandardCharsets.UTF_8,
            "8859/1", StandardCharsets.ISO_8859_1);

    /** Returns nothing if the payload does not start with an MSH segment. */
    static Optional<MessageHeader> read(byte[] payload) {
        return segment(payload).map(MessageHeader::read);
    }

    /**
     * Returns the MSH segment, or nothing if the payload does not start with one. Latin-1 maps every byte to
     * a character and back, so this cannot fail, and nothing is lost whatever the character set really is.
     */
    static Optional<String> segment(byte[] payload) {
        String segment = new String(payload, StandardCharsets.ISO_8859_1).split("[\r\n]", 2)[0];
        return segment.startsWith("MSH") && segment.length() >= SHORTEST_HEADER
                ? Optional.of(segment)
                : Optional.empty();
    }

    private static MessageHeader read(String segment) {
        String[] fields = segment.split(Pattern.quote(segment.substring(3, 4)), -1);
        String componentSeparator = segment.substring(4, 5);
        return new MessageHeader(
                component(fields, 3, 1, componentSeparator),
                component(fields, 4, 1, componentSeparator),
                component(fields, 9, 1, componentSeparator),
                component(fields, 9, 2, componentSeparator),
                component(fields, 10, 1, componentSeparator),
                component(fields, 11, 1, componentSeparator),
                component(fields, 12, 1, componentSeparator),
                component(fields, 15, 1, componentSeparator),
                component(fields, 16, 1, componentSeparator),
                component(fields, 18, 1, componentSeparator));
    }

    /** Returns nothing if MSH-18 names a character set that CareBridge does not support. */
    Optional<Charset> charset() {
        return Optional.ofNullable(CHARACTER_SETS.get(characterSet));
    }

    private static String component(String[] fields, int field, int component, String separator) {
        // MSH-1 is the field separator itself, so every later field sits one place earlier.
        int index = field - 1;
        if (index >= fields.length) {
            return "";
        }
        String[] components = fields[index].split(Pattern.quote(separator), -1);
        return component > components.length ? "" : components[component - 1].strip();
    }
}
