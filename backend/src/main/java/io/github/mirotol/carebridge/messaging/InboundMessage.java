package io.github.mirotol.carebridge.messaging;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * What we know about a message. Leaves out the payload, which contains patient data.
 *
 * @param type        what kind of message it is, or null if that is not known: it has not been read yet, its header
 *                    cannot be read or names a kind that CareBridge does not support, or it is too old
 * @param source      the configured source system, or null if it is not known
 * @param controlId   the sender's own ID for the message (MSH-10), or null if it is not usable
 * @param duplicateOf the earlier message with the same source and control ID, or null. If this message is
 *                    REJECTED, its content differs from the earlier one.
 * @param sentBy      the name of the sender token that the message came with over HTTP, or null if it came over MLLP,
 *                    which has no token, or before CareBridge recorded this
 */
public record InboundMessage(
        UUID id,
        MessageStatus status,
        Instant receivedAt,
        MessageType type,
        String source,
        String controlId,
        UUID duplicateOf,
        List<MessageIssue> issues,
        String sentBy) {

    public InboundMessage {
        issues = List.copyOf(issues);
    }

    /** A message without a sender token, as over MLLP. */
    public InboundMessage(UUID id, MessageStatus status, Instant receivedAt, MessageType type, String source,
            String controlId, UUID duplicateOf, List<MessageIssue> issues) {
        this(id, status, receivedAt, type, source, controlId, duplicateOf, issues, null);
    }
}
