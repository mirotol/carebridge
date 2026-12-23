package io.github.mirotol.carebridge.monitoring;

import java.time.Instant;
import java.util.List;

import io.github.mirotol.carebridge.fhir.FhirServerState;
import io.github.mirotol.carebridge.messaging.MessageCounts;
import io.github.mirotol.carebridge.messaging.QueueState;

/**
 * Whether everything works, at one moment.
 *
 * @param asOf          the database's clock, which the silence of a source is measured by
 * @param sources       by name
 * @param unknownSource the messages of the last 24 hours that name no configured source. One with a wrong name looks
 *                      like silence of the right source
 */
public record SystemOverview(
        Instant asOf, List<SourceState> sources, MessageCounts unknownSource, QueueState queue,
        FhirServerState fhirServer) {
}
