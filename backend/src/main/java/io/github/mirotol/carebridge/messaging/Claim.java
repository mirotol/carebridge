package io.github.mirotol.carebridge.messaging;

import java.time.Instant;
import java.util.UUID;

/**
 * The right to process a message, for a limited time. If the holder has not finished by then, we
 * assume that it has died, and somebody else may claim the message with a higher attempt number.
 *
 * @param attempt               counts every attempt since the message arrived
 * @param attemptsBeforeRestart how many of them were made before somebody last restarted the message
 * @param receivedAt            when the message arrived, which is the same for every attempt
 * @param birthDateApproved     whether a supervisor has let this attempt, and no other, replace a birth date that
 *                              contradicts the known one (ADR 23)
 */
public record Claim(UUID messageId, int attempt, int attemptsBeforeRestart, Instant receivedAt, byte[] payload,
        boolean birthDateApproved) {

    /** An attempt that nobody has approved anything for, which is nearly every attempt. */
    public Claim(UUID messageId, int attempt, int attemptsBeforeRestart, Instant receivedAt, byte[] payload) {
        this(messageId, attempt, attemptsBeforeRestart, receivedAt, payload, false);
    }

    /** Counts from 1 again after a restart, so that the message gets all its attempts once more. */
    public int attemptSinceRestart() {
        return attempt - attemptsBeforeRestart;
    }
}
