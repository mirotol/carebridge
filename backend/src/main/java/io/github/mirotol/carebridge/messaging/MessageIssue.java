package io.github.mirotol.carebridge.messaging;

/**
 * Something wrong with a message.
 *
 * @param location    the HL7 field or segment, such as "PID-3"
 * @param description written for the person who has to fix it. It must never contain a value from the
 *                    message, because issues appear in API responses and may be copied into tickets.
 */
public record MessageIssue(Severity severity, Code code, String location, String description) {

    public enum Severity {
        /** The message cannot be used. */
        ERROR,
        /** The message was used, but somebody should know about this. */
        WARNING
    }

    public enum Code {
        UNREADABLE,
        UNSUPPORTED,
        MISSING_VALUE,
        INVALID_VALUE,
        UNKNOWN_SOURCE,
        UNKNOWN_AUTHORITY,
        UNKNOWN_CODE,
        AMBIGUOUS_PATIENT,
        AMBIGUOUS_TIME
    }

    public static MessageIssue error(Code code, String location, String description) {
        return new MessageIssue(Severity.ERROR, code, location, description);
    }

    public static MessageIssue warning(Code code, String location, String description) {
        return new MessageIssue(Severity.WARNING, code, location, description);
    }

    public boolean isError() {
        return severity == Severity.ERROR;
    }
}
