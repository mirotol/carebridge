package io.github.mirotol.carebridge.hl7;

/**
 * What a message says, apart from its header. There is one type for each kind of message, and the
 * compiler points out every place that has to handle a new one.
 */
public sealed interface MessageContent permits Admission, PatientMerge, LabResults {
}
