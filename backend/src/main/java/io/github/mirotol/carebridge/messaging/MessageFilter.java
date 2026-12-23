package io.github.mirotol.carebridge.messaging;

import java.util.Set;

/**
 * Which messages to list. The conditions add up.
 *
 * @param statuses     the statuses to include. If there are none, every status is included
 * @param withWarnings whether to leave out messages without a warning
 * @param sender       whose messages to include
 */
public record MessageFilter(Set<MessageStatus> statuses, boolean withWarnings, Sender sender) {

    /** Every message. */
    public static final MessageFilter NONE = new MessageFilter(Set.of(), false, new Sender.Anybody());

    public MessageFilter {
        statuses = Set.copyOf(statuses);
    }

    public sealed interface Sender {

        record Anybody() implements Sender {
        }

        /** @param name the name of a source in the settings, or one that has been in them */
        record Source(String name) implements Sender {
        }

        /** Who names no configured source, as in {@link CountsBySource#unknown}. */
        record Unknown() implements Sender {
        }
    }
}
