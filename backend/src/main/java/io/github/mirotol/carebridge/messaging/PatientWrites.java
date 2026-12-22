package io.github.mirotol.carebridge.messaging;

import java.util.List;

/**
 * What a message writes, and for whom. All of it is patient data, so it must not reach a log, a list or an answer.
 *
 * @param patientKey identifies the patient. For a merge, the record number that survives
 * @param keys       the parts that the message writes for that patient, at least one. Two messages that share a
 *                   key could undo each other. What belongs to a record number, and not to the person, needs the
 *                   number in its key, because two numbers can become one patient
 * @param recordedAt when the sender recorded it, or null if that is not known or cannot be trusted
 * @param retiredKey the record number that a merge retires, or null for every other message. A merge gets in the way
 *                   of every message for the two patients, whatever its keys are. Always null for now, because
 *                   CareBridge still refuses merges
 */
public record PatientWrites(String patientKey, List<String> keys, TimeRange recordedAt, String retiredKey) {

    public PatientWrites {
        keys = List.copyOf(keys);
    }

    /** A message about one patient. */
    public PatientWrites(String patientKey, List<String> keys, TimeRange recordedAt) {
        this(patientKey, keys, recordedAt, null);
    }
}
