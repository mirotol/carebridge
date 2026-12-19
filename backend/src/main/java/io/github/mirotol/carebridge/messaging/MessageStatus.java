package io.github.mirotol.carebridge.messaging;

public enum MessageStatus {

    /** Saved, but not processed yet. */
    RECEIVED,

    /** Written to the FHIR server. */
    SUCCEEDED,

    /** The message itself is the problem, so sending it again unchanged cannot help. */
    REJECTED,

    /** Something outside the message went wrong. The last attempt says whether trying again may help. */
    FAILED,

    /** The same message as an earlier one, byte for byte. The earlier one is the one that counts. */
    DUPLICATE
}
