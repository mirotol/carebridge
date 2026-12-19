package io.github.mirotol.carebridge.messaging;

public enum MessageStatus {

    /** Saved, but not processed yet. */
    RECEIVED,

    /** Written to the FHIR server. */
    SUCCEEDED,

    /** The message itself is the problem, so sending it again unchanged cannot help. */
    REJECTED,

    /** Something outside the message went wrong, so trying again may help. */
    FAILED,

    /** The same source has already used this control ID. The earlier message is the one that counts. */
    DUPLICATE
}
