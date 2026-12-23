package io.github.mirotol.carebridge.messaging;

import java.time.Instant;

/**
 * The messages that are not finished.
 *
 * @param reading          saved, and in their first attempt
 * @param retrying         failed for a reason that may pass, so CareBridge tries again by itself
 * @param waiting          held up by an earlier message for the same patient
 * @param overdue          those that nothing holds up, but that nobody has started for a while. Either CareBridge
 *                         cannot keep up, or what looks for due messages has stopped
 * @param oldestReceivedAt when the oldest of all these arrived, or null if there are none
 */
public record QueueState(int reading, int retrying, int waiting, int overdue, Instant oldestReceivedAt) {
}
