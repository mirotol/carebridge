package io.github.mirotol.carebridge.hl7;

import java.util.List;

import io.github.mirotol.carebridge.messaging.MessageIssue;

/**
 * The result of reading a message.
 *
 * @param source    the configured name of the sender, or null if it is unknown
 * @param controlId null if it is missing or unusable
 * @param content   null if there are any issues
 */
public record ParsedMessage(String source, String controlId, MessageContent content, List<MessageIssue> issues) {

    public ParsedMessage {
        issues = List.copyOf(issues);
        if ((content == null) == issues.isEmpty()) {
            throw new IllegalArgumentException("A message has either content or issues");
        }
    }
}
