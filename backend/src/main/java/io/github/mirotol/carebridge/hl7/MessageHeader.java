package io.github.mirotol.carebridge.hl7;

import java.nio.charset.StandardCharsets;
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
        String version,
        String characterSet) {

    private static final int SHORTEST_HEADER = "MSH|^~\\&".length();

    /** Returns nothing if the payload does not start with an MSH segment. */
    static Optional<MessageHeader> read(byte[] payload) {
        // Latin-1 maps every byte to a character, so this cannot fail. The fields we need are ASCII.
        String segment = new String(payload, StandardCharsets.ISO_8859_1).split("[\r\n]", 2)[0];
        if (!segment.startsWith("MSH") || segment.length() < SHORTEST_HEADER) {
            return Optional.empty();
        }
        String[] fields = segment.split(Pattern.quote(segment.substring(3, 4)), -1);
        String componentSeparator = segment.substring(4, 5);
        return Optional.of(new MessageHeader(
                component(fields, 3, 1, componentSeparator),
                component(fields, 4, 1, componentSeparator),
                component(fields, 9, 1, componentSeparator),
                component(fields, 9, 2, componentSeparator),
                component(fields, 10, 1, componentSeparator),
                component(fields, 12, 1, componentSeparator),
                component(fields, 18, 1, componentSeparator)));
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
