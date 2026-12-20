package io.github.mirotol.carebridge.mapping;

import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.INVALID_VALUE;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.MISSING_VALUE;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import io.github.mirotol.carebridge.hl7.FieldValue;
import io.github.mirotol.carebridge.mapping.Hl7Time.InvalidTimeException;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.TimeRange;

/**
 * Reads when the sender recorded an event (EVN-2), which tells which of two messages has the newer data. A time that
 * cannot be used never stops a message, because the order of arrival can decide instead.
 */
final class RecordedTimes {

    private static final String LOCATION = "EVN-2";
    private static final String CONSEQUENCE = ", so the order of arrival decides whether this message is the newest";

    /** How far the sender's clock may be ahead of ours. Clocks that are set automatically differ by far less. */
    static final Duration TOLERANCE = Duration.ofMinutes(5);

    private RecordedTimes() {
    }

    /**
     * @param receivedAt when the message arrived. The time now would not do: an attempt after a long outage would
     *                   then trust a time that the first attempt did not
     * @return null if the time is missing or cannot be trusted
     */
    static TimeRange toRange(
            FieldValue<String> field, ZoneId zone, Instant receivedAt, List<MessageIssue> issues) {
        if (!(field instanceof FieldValue.Present<String>(var text))) {
            issues.add(MessageIssue.warning(MISSING_VALUE, LOCATION, "The recorded time is missing" + CONSEQUENCE));
            return null;
        }
        TimeRange recorded;
        try {
            recorded = Hl7Time.toRange(text, zone);
        } catch (InvalidTimeException e) {
            issues.add(MessageIssue.warning(INVALID_VALUE, LOCATION,
                    "The recorded time is not a valid HL7 time, or the clocks skipped it" + CONSEQUENCE));
            return null;
        }
        if (recorded.start().isAfter(receivedAt.plus(TOLERANCE))) {
            // If it counted, every correct message until then would look old.
            issues.add(MessageIssue.warning(INVALID_VALUE, LOCATION,
                    "The recorded time is later than the arrival of the message. The clock or the time zone of the "
                            + "sender may be wrong" + CONSEQUENCE));
            return null;
        }
        return recorded;
    }
}
