package io.github.mirotol.carebridge.hl7;

import java.time.Duration;

/**
 * A system that may send messages, as far as the rest of CareBridge needs to know it.
 *
 * @param name         the name in the settings, which every message from it is stored with
 * @param silenceLimit how long it may normally send nothing, or null if nobody has said so
 */
public record ConfiguredSource(String name, Duration silenceLimit) {
}
