package io.github.mirotol.carebridge.monitoring;

import java.time.Duration;
import java.time.Instant;
import java.util.function.Function;
import java.util.function.ToIntFunction;

import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

import io.github.mirotol.carebridge.fhir.FhirServerCheck;
import io.github.mirotol.carebridge.hl7.ConfiguredSource;
import io.github.mirotol.carebridge.hl7.MessageParser;
import io.github.mirotol.carebridge.messaging.MessageCounts;
import io.github.mirotol.carebridge.messaging.QueueState;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.MeterBinder;

/**
 * The numbers of the overview for a monitoring system, which can wake somebody up. It keeps them outside CareBridge,
 * where neither the login nor the audit trail protects them. So the labels are names of sources and words from this
 * class, and never an ID, a record number or a text from a message.
 *
 * <p>A number that is not known is NaN, for example while the database is down. An alert rule that compares it with
 * anything is then not met, so {@code carebridge.database.reachable} needs a rule of its own.
 */
@Component
class MonitoringMetrics implements MeterBinder {

    /** Reading all metrics is one look, not one for each of them. */
    private static final Duration KEPT = Duration.ofSeconds(5);

    /** In brackets, so that no source in the settings has this name by accident. */
    private static final String UNKNOWN_SOURCE = "(unknown)";

    private final SystemMonitor monitor;
    private final MessageParser parser;
    private final FhirServerCheck fhirServer;

    /** Null if the database could not be asked. */
    private SystemOverview latest;
    private long lookedAt;
    private boolean hasLooked;

    MonitoringMetrics(SystemMonitor monitor, MessageParser parser, FhirServerCheck fhirServer) {
        this.monitor = monitor;
        this.parser = parser;
        this.fhirServer = fhirServer;
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        for (ConfiguredSource source : parser.sources()) {
            Function<SystemOverview, SourceState> state = overview -> overview.sources().stream()
                    .filter(candidate -> candidate.name().equals(source.name()))
                    .findFirst().orElseThrow();
            gauge("carebridge.source.last.received.timestamp",
                    "When the newest message of a source arrived, whatever became of it",
                    overview -> seconds(state.apply(overview).lastReceivedAt()))
                    .tag("source", source.name()).baseUnit("seconds").register(registry);
            if (source.silenceLimit() != null) {
                Gauge.builder("carebridge.source.silence.limit", source, limited -> limited.silenceLimit().toSeconds())
                        .description("How long a source may normally send nothing")
                        .tag("source", source.name()).baseUnit("seconds")
                        .strongReference(true).register(registry);
            }
            countMessages(registry, source.name(), overview -> state.apply(overview).lastDay());
        }
        countMessages(registry, UNKNOWN_SOURCE, SystemOverview::unknownSource);

        unfinished(registry, "reading", QueueState::reading);
        unfinished(registry, "retrying", QueueState::retrying);
        unfinished(registry, "waiting", QueueState::waiting);
        gauge("carebridge.messages.overdue", "Messages that nothing holds up, but that nobody has started for a while",
                overview -> overview.queue().overdue()).register(registry);
        gauge("carebridge.messages.oldest.unfinished.timestamp", "When the oldest message arrived that is not finished",
                overview -> seconds(overview.queue().oldestReceivedAt())).baseUnit("seconds").register(registry);

        Gauge.builder("carebridge.database.reachable", this, metrics -> metrics.look() == null ? 0 : 1)
                .description("Whether CareBridge can read its own database (1) or not (0)").register(registry);
        Gauge.builder("carebridge.fhir.server.reachable", fhirServer, MonitoringMetrics::reachable)
                .description("Whether the FHIR server answered the last check (1) or not (0)").register(registry);
    }

    private void countMessages(MeterRegistry registry, String source, Function<SystemOverview, MessageCounts> counts) {
        count(registry, source, "succeeded", counts, MessageCounts::succeeded);
        count(registry, source, "rejected", counts, MessageCounts::rejected);
        count(registry, source, "failed", counts, MessageCounts::failed);
        count(registry, source, "repeated", counts, MessageCounts::repeated);
        count(registry, source, "unfinished", counts, MessageCounts::unfinished);
    }

    private void count(MeterRegistry registry, String source, String outcome,
            Function<SystemOverview, MessageCounts> counts, ToIntFunction<MessageCounts> number) {
        gauge("carebridge.messages.last.day",
                "Messages of the last 24 hours by what has become of them until now. It can go down",
                overview -> number.applyAsInt(counts.apply(overview)))
                .tag("source", source).tag("outcome", outcome).register(registry);
    }

    private void unfinished(MeterRegistry registry, String state, ToIntFunction<QueueState> number) {
        gauge("carebridge.messages.unfinished", "Messages that are not finished, of any age",
                overview -> number.applyAsInt(overview.queue())).tag("state", state).register(registry);
    }

    private Gauge.Builder<MonitoringMetrics> gauge(String name, String description,
            Function<SystemOverview, Number> value) {
        return Gauge.builder(name, this, metrics -> {
            SystemOverview overview = metrics.look();
            return overview == null ? Double.NaN : value.apply(overview).doubleValue();
        }).description(description);
    }

    /** One at a time, so that several readers do not all wait for a database that is down. */
    private synchronized SystemOverview look() {
        if (!hasLooked || System.nanoTime() - lookedAt > KEPT.toNanos()) {
            try {
                latest = monitor.look();
            } catch (DataAccessException e) {
                latest = null;
            }
            // After the look, because one that fails can take as long as the numbers are kept.
            lookedAt = System.nanoTime();
            hasLooked = true;
        }
        return latest;
    }

    private static double reachable(FhirServerCheck fhirServer) {
        Boolean reachable = fhirServer.state().reachable();
        return reachable == null ? Double.NaN : reachable ? 1 : 0;
    }

    private static double seconds(Instant time) {
        return time == null ? Double.NaN : time.toEpochMilli() / 1000.0;
    }
}
