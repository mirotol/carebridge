package io.github.mirotol.carebridge.messaging;

import com.fasterxml.jackson.annotation.JsonIgnore;

/**
 * Something wrong with a message.
 *
 * @param location    the HL7 field or segment, such as "PID-3", or null if the problem is not in the message
 * @param description written for the person who has to fix it. It must never contain a value from the
 *                    message, because issues appear in API responses and may be copied into tickets.
 */
public record MessageIssue(Severity severity, Code code, String location, String description) {

    public enum Severity {
        /** The message was not used. */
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
        UNKNOWN_PATIENT,
        UNKNOWN_VISIT,
        /** A correction or a withdrawal of something that CareBridge never had. */
        UNKNOWN_RESULT,
        AMBIGUOUS_PATIENT,
        /** A merge has retired the record number. As a warning: the message counts for the surviving patient. */
        RETIRED_NUMBER,
        AMBIGUOUS_VISIT,
        AMBIGUOUS_RESULT,
        AMBIGUOUS_TIME,
        /** The message would silently replace or take back a result. */
        CONFLICTING_RESULT,
        /** The status in the message does not fit what is known. As a warning: another one was used. */
        CONFLICTING_STATUS,
        /** What was written is valid FHIR, but does not follow its US Core profile. Always a warning. */
        PROFILE_NOT_MET,
        REUSED_CONTROL_ID,
        SUPERSEDED,
        NOT_WRITTEN
    }

    public static MessageIssue error(Code code, String location, String description) {
        return new MessageIssue(Severity.ERROR, code, location, description);
    }

    public static MessageIssue warning(Code code, String location, String description) {
        return new MessageIssue(Severity.WARNING, code, location, description);
    }

    /** Left out of JSON, where the severity already says it. */
    @JsonIgnore
    public boolean isError() {
        return severity == Severity.ERROR;
    }
}
