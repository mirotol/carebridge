package io.github.mirotol.carebridge.hl7;

import java.util.List;

/**
 * One value of PID-10 or PID-22, as sent. HL7 has room for two codes with the same meaning, from different lists.
 *
 * @param codes in the order of the message
 * @param cut   whether the library has dropped a part, see {@link Repetitions#isCut}. What is left of that part is not
 *              in the codes
 */
public record RaceOrEthnicity(List<Code> codes, boolean cut) {

    public RaceOrEthnicity {
        codes = List.copyOf(codes);
    }

    /**
     * Any part may be null, but not both the code and the text.
     *
     * @param codeSystem the name of the list, such as "CDCREC"
     */
    public record Code(String code, String text, String codeSystem) {
    }
}
