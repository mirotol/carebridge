package io.github.mirotol.carebridge.messaging;

import java.util.Set;

/**
 * A message after it has been read.
 *
 * @param overtaken the keys from {@link PatientWrites} that this attempt must not write, because a newer message
 *                  has written them. Patient data
 */
public record Reading(InboundMessage message, Set<String> overtaken) {

    public Reading {
        overtaken = Set.copyOf(overtaken);
    }
}
