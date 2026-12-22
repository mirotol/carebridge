package io.github.mirotol.carebridge.messaging;

import java.util.Set;

/**
 * A message after it has been read.
 *
 * @param overtaken    the keys from {@link PatientWrites} that this attempt must not write, because a newer message
 *                     has written them. Patient data
 * @param survivingKey the record number that is used instead of the one in {@link PatientWrites#patientKey()}, because
 *                     a merge has retired that one. Null if it is not retired, or if the message cannot be written
 *                     now. Patient data. Nobody asks for it yet, because CareBridge still refuses merges
 */
public record Reading(InboundMessage message, Set<String> overtaken, String survivingKey) {

    public Reading {
        overtaken = Set.copyOf(overtaken);
    }

    /** A message with a record number that is not retired. */
    public Reading(InboundMessage message, Set<String> overtaken) {
        this(message, overtaken, null);
    }
}
