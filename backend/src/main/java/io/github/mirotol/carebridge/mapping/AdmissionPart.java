package io.github.mirotol.carebridge.mapping;

/** What an admission, an update or a discharge writes. Each part can be out of date without the other. */
public enum AdmissionPart {

    /** The patient's own data, from PID. */
    PATIENT,

    /** One visit, from PV1, except its end. */
    VISIT,

    /**
     * Whether and when that visit ended. A message that says nothing about it does not write it, so a late discharge
     * is not lost behind a newer message that only changed a name.
     */
    END
}
