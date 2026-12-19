package io.github.mirotol.carebridge.hl7;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/** Makes a message readable for a person, also if {@link AdmissionParser} has to refuse it. */
public final class MessageText {

    private MessageText() {
    }

    /**
     * Decodes with the character set that the message names, or with UTF-8 if it names none that we know.
     * Never fails: bytes that are not valid in that character set become the replacement character U+FFFD,
     * which shows where the problem is. Everything else stays as it was sent, including the line ends.
     */
    public static String decode(byte[] payload) {
        Charset characterSet = MessageHeader.read(payload)
                .flatMap(MessageHeader::charset)
                .orElse(StandardCharsets.UTF_8);
        return new String(payload, characterSet);
    }
}
