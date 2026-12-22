package io.github.mirotol.carebridge.messaging;

/** The kinds of message that CareBridge can use. */
public enum MessageType {

    /** The patient and the visit. If a newer message has written one of them, the other is still used. */
    ADMISSION(true),

    /** The patient, and often a visit too. Used like an admission. */
    PATIENT_UPDATE(true),

    /** The patient, and a visit that has ended. Used like an admission. */
    DISCHARGE(true),

    /** The patient, and a visit that has not ended after all. Used like an admission. */
    DISCHARGE_CANCELLED(true),

    /** The patient, and a visit that does not take place after all. Used like an admission. */
    ADMISSION_CANCELLED(true),

    /** Two record numbers of one patient, of which only one stays in use. */
    PATIENT_MERGE(false),

    /** One or more orders. They are used together or not at all. */
    LAB_RESULTS(false);

    private final boolean divisible;

    MessageType(boolean divisible) {
        this.divisible = divisible;
    }

    /** Whether a message can be used without the parts that a newer one has written. */
    boolean isDivisible() {
        return divisible;
    }
}
