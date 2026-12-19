package io.github.mirotol.carebridge.messaging;

public enum MessageStatus {

    /** Saved, but the first attempt to process it has not finished yet. */
    RECEIVED,

    /** Read, but an earlier message for the same patient has to be finished first. */
    WAITING,

    /** Written to the FHIR server. */
    SUCCEEDED,

    /** The message itself is the problem, so sending it again unchanged cannot help. */
    REJECTED,

    /** Something outside the message went wrong that may pass. CareBridge tries again by itself. */
    RETRY_PENDING,

    /** Something outside the message went wrong, and CareBridge has given up. A person has to look at it. */
    FAILED,

    /** The same message as an earlier one, byte for byte. The earlier one is the one that counts. */
    DUPLICATE
}
