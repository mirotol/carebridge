package io.github.mirotol.carebridge.messaging;

import java.util.UUID;

/**
 * The right to process a message, for a limited time. If the holder has not finished by then, we
 * assume that it has died, and somebody else may claim the message with a higher attempt number.
 *
 * @param attempt               counts every attempt since the message arrived
 * @param attemptsBeforeRestart how many of them were made before somebody last restarted the message
 */
public record Claim(UUID messageId, int attempt, int attemptsBeforeRestart, byte[] payload) {

    /** Counts from 1 again after a restart, so that the message gets all its attempts once more. */
    public int attemptSinceRestart() {
        return attempt - attemptsBeforeRestart;
    }
}
