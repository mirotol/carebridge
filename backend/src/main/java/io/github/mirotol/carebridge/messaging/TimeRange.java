package io.github.mirotol.carebridge.messaging;

import java.time.Instant;

/**
 * A moment that is only known to lie between two others. "08:30" is some time in that minute. If two ranges
 * overlap, nobody can say which moment came first.
 *
 * @param start the earliest possible moment
 * @param end   the first moment that is too late
 */
public record TimeRange(Instant start, Instant end) {

    public TimeRange {
        if (!start.isBefore(end)) {
            throw new IllegalArgumentException("A range must end after it starts");
        }
    }
}
