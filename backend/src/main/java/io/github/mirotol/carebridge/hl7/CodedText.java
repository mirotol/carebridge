package io.github.mirotol.carebridge.hl7;

import java.util.List;

/**
 * A code as HL7 v2 sends it: often the same meaning in two code systems, and a text for a person.
 *
 * @param codes        in the order of the message. Empty if there is only an original text
 * @param originalText what the author wrote or chose, or null
 */
public record CodedText(List<Code> codes, String originalText) {

    public CodedText {
        codes = List.copyOf(codes);
    }

    /**
     * One code with its text. Either may be null, but not both.
     *
     * @param system the URI of the code system, or null if the message names one that we do not know
     */
    public record Code(String code, String text, String system) {
    }
}
