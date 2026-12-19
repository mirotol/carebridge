package io.github.mirotol.carebridge.messaging;

/**
 * One reason why a message was rejected.
 *
 * @param location    the HL7 field or segment, such as "PID-3"
 * @param description written for the person who has to fix it. It must never contain a value from the
 *                    message, because issues appear in API responses and may be copied into tickets.
 */
public record MessageIssue(Code code, String location, String description) {

    public enum Code {
        UNREADABLE,
        UNSUPPORTED,
        MISSING_VALUE,
        INVALID_VALUE,
        UNKNOWN_SOURCE,
        UNKNOWN_AUTHORITY,
        AMBIGUOUS_PATIENT
    }
}
