package io.github.mirotol.carebridge.mapping;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Period;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAmount;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.mirotol.carebridge.messaging.TimeRange;

/**
 * Converts HL7 v2 times, written as {@code YYYY[MM[DD[HH[MM[SS[.S[S[S[S]]]]]]]]][+/-ZZZZ]}, to FHIR.
 * The result is only as precise as the original: a day stays a day and does not become midnight.
 */
final class Hl7Time {

    private static final Pattern FORMAT = Pattern.compile(
            "(?<year>\\d{4})(?:(?<month>\\d{2})(?:(?<day>\\d{2})(?:(?<hour>\\d{2})"
                    + "(?:(?<minute>\\d{2})(?:(?<second>\\d{2})(?:\\.(?<fraction>\\d{1,4}))?)?)?)?)?)?"
                    + "(?<offset>[+-]\\d{4})?");

    private static final DateTimeFormatter LOCAL_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss");

    enum Note {
        NONE,
        /** The clocks went back, so this local time happened twice. The first one was used. */
        HAPPENED_TWICE,
        /** Only the hour was given. FHIR needs minutes too, so only the day was kept. */
        HOUR_DROPPED
    }

    /** @param value in FHIR notation */
    record Converted(String value, Note note) {
    }

    /** The text is not an HL7 time, or it names a moment that never existed. */
    static final class InvalidTimeException extends Exception {

        private static final long serialVersionUID = 1L;
    }

    private Hl7Time() {
    }

    /** Ignores any time of day, and never shifts the date between zones: a birthday is a calendar day. */
    static String toDate(String text) throws InvalidTimeException {
        return date(match(text));
    }

    static Converted toDateTime(String text, ZoneId sourceZone) throws InvalidTimeException {
        Matcher parts = match(text);
        String date = date(parts);
        if (parts.group("hour") == null) {
            return new Converted(date, Note.NONE);
        }
        if (parts.group("minute") == null) {
            return new Converted(date, Note.HOUR_DROPPED);
        }
        try {
            LocalDateTime local = LocalDate.parse(date).atTime(
                    number(parts, "hour"),
                    number(parts, "minute"),
                    parts.group("second") == null ? 0 : number(parts, "second"));
            List<ZoneOffset> offsets = parts.group("offset") == null
                    ? sourceZone.getRules().getValidOffsets(local)
                    : List.of(ZoneOffset.of(parts.group("offset")));
            if (offsets.isEmpty()) {
                // The clocks went forward and skipped this time.
                throw new InvalidTimeException();
            }
            String fraction = parts.group("fraction") == null ? "" : "." + parts.group("fraction");
            return new Converted(
                    LOCAL_TIME.format(local) + fraction + offsets.getFirst().getId(),
                    offsets.size() > 1 ? Note.HAPPENED_TWICE : Note.NONE);
        } catch (DateTimeException e) {
            throw new InvalidTimeException();
        }
    }

    /**
     * Every moment that the text can mean. How long that is depends on its precision: a second, a minute or a day.
     * If the clocks went back and this local time happened twice, the range includes both.
     */
    static TimeRange toRange(String text, ZoneId sourceZone) throws InvalidTimeException {
        Matcher parts = match(text);
        date(parts);
        String fraction = parts.group("fraction");
        TemporalAmount precision = fraction != null ? Duration.ofSeconds(1).dividedBy((long) Math.pow(10, fraction.length()))
                : parts.group("second") != null ? Duration.ofSeconds(1)
                : parts.group("minute") != null ? Duration.ofMinutes(1)
                : parts.group("hour") != null ? Duration.ofHours(1)
                : parts.group("day") != null ? Period.ofDays(1)
                : parts.group("month") != null ? Period.ofMonths(1)
                : Period.ofYears(1);
        try {
            ZoneId zone = parts.group("offset") == null ? sourceZone : ZoneOffset.of(parts.group("offset"));
            LocalDateTime start = LocalDate.of(
                            number(parts, "year"), number(parts, "month", 1), number(parts, "day", 1))
                    .atTime(number(parts, "hour", 0), number(parts, "minute", 0), number(parts, "second", 0));
            if (fraction != null) {
                start = start.plus(((Duration) precision).multipliedBy(Integer.parseInt(fraction)));
            }
            if (parts.group("hour") != null && zone.getRules().getValidOffsets(start).isEmpty()) {
                // The clocks went forward and skipped this time.
                throw new InvalidTimeException();
            }
            // Not the start of what comes next: 01:00 can happen twice although 00:59 happened only once.
            LocalDateTime last = start.plus(precision).minusNanos(1);
            return new TimeRange(
                    start.atZone(zone).withEarlierOffsetAtOverlap().toInstant(),
                    last.atZone(zone).withLaterOffsetAtOverlap().toInstant().plusNanos(1));
        } catch (DateTimeException e) {
            throw new InvalidTimeException();
        }
    }

    /** Whether the text has seconds. {@link #toDateTime} adds zeros if not, because FHIR needs them in every time. */
    static boolean isPreciseToTheSecond(String text) {
        Matcher parts = FORMAT.matcher(text);
        return parts.matches() && parts.group("second") != null;
    }

    private static Matcher match(String text) throws InvalidTimeException {
        Matcher parts = FORMAT.matcher(text);
        if (!parts.matches()) {
            throw new InvalidTimeException();
        }
        return parts;
    }

    /** Returns YYYY, YYYY-MM or YYYY-MM-DD, whichever the message supports. */
    private static String date(Matcher parts) throws InvalidTimeException {
        String year = parts.group("year");
        String month = parts.group("month");
        String day = parts.group("day");
        try {
            // Filling the gaps with 1 only checks that the parts we do have are real.
            LocalDate.of(number(parts, "year"), month == null ? 1 : number(parts, "month"),
                    day == null ? 1 : number(parts, "day"));
        } catch (DateTimeException e) {
            throw new InvalidTimeException();
        }
        if (year.equals("0000")) {
            throw new InvalidTimeException();
        }
        return month == null ? year : day == null ? year + "-" + month : year + "-" + month + "-" + day;
    }

    private static int number(Matcher parts, String name) {
        return Integer.parseInt(parts.group(name));
    }

    private static int number(Matcher parts, String name, int ifMissing) {
        return parts.group(name) == null ? ifMissing : number(parts, name);
    }
}
