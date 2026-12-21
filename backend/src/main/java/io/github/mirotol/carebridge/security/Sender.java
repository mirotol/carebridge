package io.github.mirotol.carebridge.security;

import java.io.Serializable;
import java.util.Set;

/**
 * A sending system that has shown a valid token, and the sources it may send for. Security says who the sender is;
 * whether a message really comes from one of these sources is for the code that reads messages to compare.
 *
 * @param name    the name the token was created with, such as hospital-a-engine. Never the token itself.
 * @param sources the names of configured sources, as in {@code carebridge.hl7.sources}
 */
public record Sender(String name, Set<String> sources) implements Serializable {

    /**
     * The challenge for a message from a source that the token may not send for. RFC 6750, section 3.1, names this
     * error for a token that is valid but does not reach far enough, with {@code 403}.
     */
    public static final String WRONG_SOURCE_CHALLENGE = "Bearer realm=\"CareBridge\", error=\"insufficient_scope\"";

    public Sender {
        sources = Set.copyOf(sources);
    }

    /** @param source the configured source that a message names, or null if it names none */
    public boolean maySendFor(String source) {
        return source != null && sources.contains(source);
    }
}
