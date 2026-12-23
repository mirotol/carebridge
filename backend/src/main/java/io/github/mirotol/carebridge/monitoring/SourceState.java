package io.github.mirotol.carebridge.monitoring;

import java.time.Duration;
import java.time.Instant;

import io.github.mirotol.carebridge.messaging.MessageCounts;

/**
 * What is known about a system that sends messages.
 *
 * @param lastReceivedAt      when its newest message arrived, whatever became of it, or null if there has been none
 * @param silenceLimitSeconds how long it may normally send nothing, or null if nobody has said so
 * @param silent              whether it has sent nothing for longer than that. Never true for a source that has not
 *                            sent anything yet, or a new installation would begin with alarms
 * @param lastDay             the messages of the last 24 hours
 */
public record SourceState(
        String name, Instant lastReceivedAt, Long silenceLimitSeconds, boolean silent, MessageCounts lastDay) {

    static SourceState of(String name, Duration silenceLimit, Instant lastReceivedAt, MessageCounts lastDay,
            Instant now) {
        boolean silent = silenceLimit != null && lastReceivedAt != null
                && lastReceivedAt.plus(silenceLimit).isBefore(now);
        return new SourceState(name, lastReceivedAt, silenceLimit == null ? null : silenceLimit.toSeconds(), silent,
                lastDay);
    }
}
