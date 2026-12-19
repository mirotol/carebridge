package io.github.mirotol.carebridge.messaging;

import java.util.List;

/**
 * Part of the list of messages, newest first.
 *
 * @param nextCursor where the next page starts, or null if this is the last one
 */
public record MessagePage(List<InboundMessage> messages, String nextCursor) {

    public MessagePage {
        messages = List.copyOf(messages);
    }
}
