package io.github.mirotol.carebridge.monitoring;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.TreeMap;

import org.springframework.stereotype.Service;

import io.github.mirotol.carebridge.fhir.FhirServerCheck;
import io.github.mirotol.carebridge.hl7.ConfiguredSource;
import io.github.mirotol.carebridge.hl7.MessageParser;
import io.github.mirotol.carebridge.messaging.CountsBySource;
import io.github.mirotol.carebridge.messaging.MessageStatistics;

/** Compares what has arrived with what is normal. */
@Service
public class SystemMonitor {

    /** Not "today", which depends on whose time zone, and is almost empty just after midnight. */
    private static final Duration COUNTED = Duration.ofHours(24);

    /** Much longer than the pause between two looks for due messages, so that a short backlog is no reason to worry. */
    private static final Duration GRACE = Duration.ofMinutes(5);

    private final MessageStatistics messages;
    private final List<ConfiguredSource> configured;
    private final FhirServerCheck fhirServer;

    SystemMonitor(MessageStatistics messages, MessageParser parser, FhirServerCheck fhirServer) {
        this.messages = messages;
        this.fhirServer = fhirServer;
        this.configured = parser.sources();
    }

    public SystemOverview look() {
        Instant now = messages.now();
        CountsBySource lastDay = messages.countBySourceSince(now.minus(COUNTED));
        // By name. A source that has just been removed from the settings keeps its line for a day.
        var limits = new TreeMap<String, Duration>();
        lastDay.known().keySet().forEach(name -> limits.put(name, null));
        configured.forEach(source -> limits.put(source.name(), source.silenceLimit()));
        List<SourceState> sources = limits.entrySet().stream()
                .map(source -> SourceState.of(source.getKey(), source.getValue(),
                        messages.findLastReceivedAt(source.getKey()).orElse(null),
                        lastDay.of(source.getKey()), now))
                .toList();
        return new SystemOverview(now, sources, lastDay.unknown(), messages.findQueueState(GRACE),
                fhirServer.state());
    }
}
