package io.github.mirotol.carebridge.audit;

/** Why HL7 over HTTP was refused before it was stored. */
public enum Refusal {
    NO_TOKEN("no sender token"),
    INVALID_TOKEN("a sender token that is unknown or revoked"),
    WRONG_SOURCE("a source that the token may not send for");

    private final String words;

    Refusal(String words) {
        this.words = words;
    }

    String words() {
        return words;
    }
}
