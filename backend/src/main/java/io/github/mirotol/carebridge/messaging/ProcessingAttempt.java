package io.github.mirotol.carebridge.messaging;

import java.time.Instant;

/**
 * One try at processing a message.
 *
 * @param number     counts from 1 for each message
 * @param finishedAt null while the attempt runs, and for good if CareBridge stopped in the middle of it
 *                   or a newer attempt replaced it
 * @param outcome    null as long as finishedAt is
 * @param reason     why the attempt failed, or null if it did not. Never contains patient data.
 */
public record ProcessingAttempt(int number, Instant startedAt, Instant finishedAt, Outcome outcome, String reason) {

    public enum Outcome {
        SUCCEEDED,
        REJECTED,
        DUPLICATE,
        /** An earlier message for the same patient has to be finished first. */
        POSTPONED,
        /** The same attempt may succeed later, without anybody changing anything. */
        TEMPORARY_FAILURE,
        /** Trying again is pointless until a person has fixed something. */
        PERMANENT_FAILURE
    }
}
