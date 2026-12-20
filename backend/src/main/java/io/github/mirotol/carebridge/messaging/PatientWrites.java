package io.github.mirotol.carebridge.messaging;

import java.util.List;

/**
 * What a message writes, and for whom. All of it is patient data, so it must not reach a log, a list or an answer.
 *
 * @param patientKey identifies the patient
 * @param keys       the parts that the message writes for that patient, at least one. Two messages that share a
 *                   key could undo each other
 * @param recordedAt when the sender recorded it, or null if that is not known or cannot be trusted
 */
public record PatientWrites(String patientKey, List<String> keys, TimeRange recordedAt) {

    public PatientWrites {
        keys = List.copyOf(keys);
    }
}
