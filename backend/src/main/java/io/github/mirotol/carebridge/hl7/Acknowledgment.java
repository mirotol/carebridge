package io.github.mirotol.carebridge.hl7;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.mirotol.carebridge.messaging.MessageIssue;

/**
 * Builds the HL7 message that answers another one (ACK), in the original acknowledgment mode of
 * <a href="https://www.hl7.eu/HL7v2x/v251/std251/ch02.html">HL7 v2.5.1, section 2.9.2</a>.
 *
 * <p>From the message it repeats only the header fields that the standard asks for. Everything else is our own
 * text, so no patient data gets into an answer.
 */
public final class Acknowledgment {

    /** HL7 table 0008, without the codes of the enhanced mode. */
    public enum Code {
        /** Accepted. The sender is done with the message. */
        AA,
        /** There is a problem with the message or its outcome. Sending it again unchanged does not help. */
        AE,
        /** Refused because of its type, processing ID, version or acknowledgment mode, or because it was not stored. */
        AR
    }

    /** Enough to see what is wrong. A message can have thousands of problems, and the operator UI shows all. */
    static final int MAX_ISSUES = 50;

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmssxx");
    private static final Pattern TRIGGER_EVENT = Pattern.compile("[A-Z0-9]{3}");
    /** Such as PID, PID-3 or OBX[2]-5. HL7 allows two digits for the numbers (data type ERL). */
    private static final Pattern LOCATION = Pattern.compile("([A-Z][A-Z0-9]{2})(?:\\[(\\d{1,2})])?(?:-(\\d{1,2}))?");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final EchoedHeader echo;
    /** Null if the message has no usable header. */
    private final MessageHeader header;
    private final StringBuilder text = new StringBuilder();

    private Acknowledgment(byte[] payload) {
        echo = EchoedHeader.of(payload);
        header = echo == EchoedHeader.NOTHING ? null : MessageHeader.read(payload).orElseThrow();
    }

    /**
     * Never fails, whatever the message looks like. Without a usable header there is nothing to repeat, so the
     * answer has the usual delimiters and an empty MSA-2.
     *
     * @param payload the message to answer. Its beginning is enough, as long as that includes the header
     */
    public static byte[] of(byte[] payload, Code code, List<MessageIssue> issues) {
        var acknowledgment = new Acknowledgment(payload);
        acknowledgment.addHeader();
        acknowledgment.addSegment("MSA", code.name(), acknowledgment.echo.field(10));
        issues.stream()
                // Errors first, in case there are too many. The sort keeps the order of the others.
                .sorted(Comparator.comparing(MessageIssue::severity))
                .limit(MAX_ISSUES)
                .forEach(acknowledgment::addIssue);
        // The same character set that the header was read with, so the repeated fields get their bytes back.
        return acknowledgment.text.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    private void addHeader() {
        String trigger = header != null && TRIGGER_EVENT.matcher(header.triggerEvent()).matches()
                ? header.triggerEvent()
                : "";
        addSegment("MSH", echo.encodingCharacters(),
                // We answer under the name that the sender used for us.
                echo.field(5), echo.field(6), echo.field(3), echo.field(4),
                echo.escape(OffsetDateTime.now(ZoneOffset.UTC).format(TIME)), "",
                components("ACK", trigger, "ACK"), newControlId(), echo.field(11), echo.escape("2.5.1"),
                "", "", "", "", "",
                // Our own text is ASCII, which is part of every character set that we support.
                echo.field(18));
    }

    private void addIssue(MessageIssue issue) {
        Matcher location = LOCATION.matcher(issue.location() == null ? "" : issue.location());
        String erl = "";
        String description = issue.description();
        if (location.matches()) {
            String sequence = location.group(2) == null ? "1" : location.group(2);
            erl = isMessageType(issue)
                    ? components("MSH", "1", "9", "1", Integer.toString(wrongPartOfMessageType()))
                    : location.group(3) == null
                            ? components(location.group(1), sequence)
                            : components(location.group(1), sequence, location.group(3));
        } else if (issue.location() != null) {
            description = issue.location() + ": " + description;
        }
        ErrorCondition condition = conditionOf(issue);
        addSegment("ERR", "", erl,
                components(condition.code, condition.text, "HL70357"),
                issue.isError() ? "E" : "W",
                // The HL7 codes are coarse, so ours goes with them. L marks a local code (HL7 table 0396).
                components(issue.code().name(), "", "L"), "", "",
                echo.escape(description));
    }

    /** HL7 table 0357, as far as we use it. */
    private enum ErrorCondition {
        SEGMENT_SEQUENCE("100", "Segment sequence error"),
        REQUIRED_FIELD("101", "Required field missing"),
        DATA_TYPE("102", "Data type error"),
        TABLE_VALUE("103", "Table value not found"),
        MESSAGE_TYPE("200", "Unsupported message type"),
        EVENT_CODE("201", "Unsupported event code"),
        PROCESSING_ID("202", "Unsupported processing id"),
        VERSION("203", "Unsupported version id"),
        UNKNOWN_KEY("204", "Unknown key identifier"),
        DUPLICATE_KEY("205", "Duplicate key identifier"),
        INTERNAL("207", "Application internal error");

        private final String code;
        private final String text;

        ErrorCondition(String code, String text) {
            this.code = code;
            this.text = text;
        }
    }

    /** Our codes are finer than HL7's, so this is the nearest one and not always an exact match. */
    private ErrorCondition conditionOf(MessageIssue issue) {
        String location = issue.location() == null ? "" : issue.location();
        boolean wholeSegment = !location.contains("-");
        return switch (issue.code()) {
            case UNREADABLE -> wholeSegment ? ErrorCondition.SEGMENT_SEQUENCE : ErrorCondition.DATA_TYPE;
            case MISSING_VALUE -> wholeSegment ? ErrorCondition.SEGMENT_SEQUENCE : ErrorCondition.REQUIRED_FIELD;
            case UNSUPPORTED -> switch (location) {
                case "MSH-9" -> wrongPartOfMessageType() == 2 ? ErrorCondition.EVENT_CODE : ErrorCondition.MESSAGE_TYPE;
                case "MSH-11" -> ErrorCondition.PROCESSING_ID;
                case "MSH-12" -> ErrorCondition.VERSION;
                // The only general code for a rejection.
                case "MSH-15" -> ErrorCondition.INTERNAL;
                case "MSH-18" -> ErrorCondition.TABLE_VALUE;
                default -> ErrorCondition.DATA_TYPE;
            };
            case INVALID_VALUE, AMBIGUOUS_TIME, CONFLICTING_STATUS -> ErrorCondition.DATA_TYPE;
            case UNKNOWN_SOURCE, UNKNOWN_AUTHORITY, UNKNOWN_CODE -> ErrorCondition.TABLE_VALUE;
            // The identifier does not lead to exactly one record.
            case UNKNOWN_PATIENT, UNKNOWN_VISIT, UNKNOWN_RESULT, AMBIGUOUS_PATIENT, AMBIGUOUS_VISIT, AMBIGUOUS_RESULT,
                    RETIRED_NUMBER -> ErrorCondition.UNKNOWN_KEY;
            case CONFLICTING_RESULT, REUSED_CONTROL_ID -> ErrorCondition.DUPLICATE_KEY;
            case PROFILE_NOT_MET, SUPERSEDED, NOT_WRITTEN -> ErrorCondition.INTERNAL;
        };
    }

    private static boolean isMessageType(MessageIssue issue) {
        return issue.code() == MessageIssue.Code.UNSUPPORTED && "MSH-9".equals(issue.location());
    }

    /** The component of MSH-9 that we do not support: 1 is the type, 2 the event and 3 the structure. */
    private int wrongPartOfMessageType() {
        if (header == null || !MessageTypes.isKnownType(header.messageType())) {
            return 1;
        }
        return MessageTypes.of(header).isEmpty() ? 2 : 3;
    }

    /** Unique, and at most 20 characters long, which is all that HL7 v2.5.1 allows for a control ID. */
    private static String newControlId() {
        return new BigInteger(100, RANDOM).toString(36).toUpperCase(Locale.ROOT);
    }

    private String components(String... components) {
        var escaped = new StringBuilder();
        for (int i = 0; i < components.length; i++) {
            escaped.append(i == 0 ? "" : echo.componentSeparator()).append(echo.escape(components[i]));
        }
        return escaped.toString();
    }

    /** @param fields what comes after the name, already escaped. Empty ones at the end are left out */
    private void addSegment(String name, String... fields) {
        int used = fields.length;
        while (used > 0 && fields[used - 1].isEmpty()) {
            used--;
        }
        text.append(name);
        for (int i = 0; i < used; i++) {
            text.append(echo.fieldSeparator()).append(fields[i]);
        }
        text.append('\r');
    }
}
