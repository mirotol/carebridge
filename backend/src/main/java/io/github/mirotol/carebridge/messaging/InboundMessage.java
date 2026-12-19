package io.github.mirotol.carebridge.messaging;

import java.time.Instant;
import java.util.UUID;

/** What we know about a message. Leaves out the payload, which contains patient data. */
public record InboundMessage(UUID id, MessageStatus status, Instant receivedAt) {
}
