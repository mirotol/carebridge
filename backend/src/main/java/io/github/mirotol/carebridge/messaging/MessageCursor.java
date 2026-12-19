package io.github.mirotol.carebridge.messaging;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A place in the list of messages: right after the message it names. Unlike a page number, it stays in the
 * same place when new messages arrive. The ID tells messages apart that arrived at the same moment.
 */
public record MessageCursor(Instant receivedAt, UUID id) {

    /** Microseconds, because that is how precisely PostgreSQL stores a time. 18 digits can never overflow. */
    private static final Pattern TEXT = Pattern.compile("([0-9]{1,18})_([0-9a-f-]{36})");

    /** @throws IllegalArgumentException if the text does not come from {@link #toString()} */
    public static MessageCursor parse(String text) {
        Matcher parts = TEXT.matcher(text);
        if (!parts.matches()) {
            throw new IllegalArgumentException("Not a cursor");
        }
        return new MessageCursor(
                Instant.EPOCH.plus(Long.parseLong(parts.group(1)), ChronoUnit.MICROS), UUID.fromString(parts.group(2)));
    }

    /** Safe to use in a URL as it is. */
    @Override
    public String toString() {
        return ChronoUnit.MICROS.between(Instant.EPOCH, receivedAt) + "_" + id;
    }
}
