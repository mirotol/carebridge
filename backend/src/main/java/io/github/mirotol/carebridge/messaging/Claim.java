package io.github.mirotol.carebridge.messaging;

import java.util.UUID;

/**
 * The right to process a message, for a limited time. If the holder has not finished by then, we
 * assume that it has died, and somebody else may claim the message with a higher attempt number.
 */
public record Claim(UUID messageId, int attempt, byte[] payload) {
}
