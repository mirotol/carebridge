package io.github.mirotol.carebridge.mapping;

/** What an admission, an update or a discharge writes. Each part can be out of date without the other. */
public enum AdmissionPart {

    /** The patient's own data, from PID. */
    PATIENT,

    /** One visit, from PV1. */
    VISIT
}
