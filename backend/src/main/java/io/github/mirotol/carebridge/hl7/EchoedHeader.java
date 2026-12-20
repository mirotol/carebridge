package io.github.mirotol.carebridge.hl7;

import java.util.regex.Pattern;

/**
 * What an answer takes over from the header of a message: the delimiters, and fields exactly as they were sent.
 * A repeated field needs no escaping, because the answer uses the same delimiters.
 *
 * @param fieldSeparator     MSH-1
 * @param encodingCharacters MSH-2: the separators for components and repetitions, then perhaps the escape
 *                           character and the subcomponent separator. HL7 lets a sender omit the last two.
 * @param fields             the whole segment, split at the field separator
 */
record EchoedHeader(String fieldSeparator, String encodingCharacters, String[] fields) {

    /** The usual delimiters and no fields, for a message without a usable header. */
    static final EchoedHeader NOTHING = new EchoedHeader("|", "^~\\&", new String[0]);

    /** More than any field that we repeat may have: in v2.5.1 the longest are MSH-3 and MSH-4 with 227. */
    private static final int LONGEST_FIELD = 250;

    /** The escape sequence for each delimiter, in the order in which the header names them. */
    private static final String ESCAPE_CODES = "FSRET";

    /** Returns {@link #NOTHING} if the message has no header, or if its delimiters make no sense. */
    static EchoedHeader of(byte[] payload) {
        return MessageHeader.segment(payload).map(EchoedHeader::read).orElse(NOTHING);
    }

    private static EchoedHeader read(String segment) {
        String separator = segment.substring(3, 4);
        String[] fields = segment.split(Pattern.quote(separator), -1);
        // Later versions have a fifth character, which v2.5.1 does not know.
        String encoding = fields[1].substring(0, Math.min(4, fields[1].length()));
        String delimiters = separator + encoding;
        boolean usable = encoding.length() >= 2
                && delimiters.chars().distinct().count() == delimiters.length()
                && delimiters.chars().allMatch(c -> c > ' ' && c < 0x7F && !Character.isLetterOrDigit(c));
        return usable ? new EchoedHeader(separator, encoding, fields) : NOTHING;
    }

    /**
     * Returns an MSH field as it was sent, or nothing if the message has none. Also leaves out a field that is
     * too long or has a control character. Neither is a normal value, and 0x1C could end the answer too early.
     *
     * @param number 3 or higher
     */
    String field(int number) {
        // MSH-1 is the field separator itself, so every later field sits one place earlier.
        String field = number - 1 < fields.length ? fields[number - 1] : "";
        boolean usable = field.length() <= LONGEST_FIELD && field.chars().noneMatch(c -> c < ' ' || c == 0x7F);
        return usable ? field : "";
    }

    String componentSeparator() {
        return encodingCharacters.substring(0, 1);
    }

    /** Protects delimiters in our own text. If the message names no escape character, they become spaces. */
    String escape(String text) {
        String delimiters = fieldSeparator + encodingCharacters;
        var escaped = new StringBuilder();
        for (char c : text.toCharArray()) {
            int delimiter = delimiters.indexOf(c);
            if (delimiter < 0) {
                escaped.append(c);
            } else if (encodingCharacters.length() < 3) {
                escaped.append(' ');
            } else {
                char escape = encodingCharacters.charAt(2);
                escaped.append(escape).append(ESCAPE_CODES.charAt(delimiter)).append(escape);
            }
        }
        return escaped.toString();
    }
}
