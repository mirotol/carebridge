package io.github.mirotol.carebridge.audit;

/** What happened. Stored by name, so a name must never change; a new event needs no change to the table. */
public enum AuditEvent {
    LOGIN,
    /** The name is recorded only if such a user exists. Otherwise it may be a password typed into the wrong field. */
    LOGIN_FAILED,
    LOGOUT,
    /** The original message, which has patient data in it. */
    ORIGINAL_MESSAGE_VIEWED,
    /** The patients who have the record number of a message. */
    MESSAGE_PATIENTS_FOUND,
    /** By which field, and how many were found. Never the value that was searched for. */
    PATIENTS_SEARCHED,
    /** A patient with their visits. */
    PATIENT_VIEWED,
    LAB_REPORTS_VIEWED,
    /** A person asked to try a failed message again. What came of it is in the message's attempts. */
    RETRY_REQUESTED,
    /**
     * A supervisor let a rejected patient update replace a birth date that contradicts the known one. Recorded with
     * the claim of the attempt, before it writes anything. What came of it is in the message's attempts.
     */
    BIRTH_DATE_APPROVED,
    /** HL7 over HTTP that was refused before it was stored, so there is no message to point to. */
    MESSAGE_REFUSED,
    AUDIT_TRAIL_READ,
    USER_CREATED,
    USER_PASSWORD_CHANGED,
    USER_DISABLED,
    USER_ENABLED,
    SENDER_TOKEN_CREATED,
    SENDER_TOKEN_REVOKED
}
