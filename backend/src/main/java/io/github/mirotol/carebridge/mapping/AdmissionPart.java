package io.github.mirotol.carebridge.mapping;

/**
 * What a message of the admission system says something about. For each part, it can be out of date without being so
 * for the others.
 */
public enum AdmissionPart {

    /** The patient's own data, from PID. */
    PATIENT,

    /** One visit, from PV1, except the parts below. */
    VISIT,

    /**
     * Whether and when that visit ended. A message that says nothing about it does not write it, so a late discharge
     * is not lost behind a newer message that only changed a name.
     */
    END,

    /**
     * Whether that visit takes place at all. Every admission says yes and every cancelled admission no. No other
     * message writes it, so neither of the two is lost behind a newer update.
     */
    TAKES_PLACE,

    /**
     * Whether a discharge and a cancelled admission contradict each other. Only these two have it. Nothing is stored
     * for it: it tells the later one to arrive whether the other is newer. {@link #END} cannot tell, because an update
     * can write that too.
     */
    DISCHARGE
}
