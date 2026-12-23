package io.github.mirotol.carebridge.monitoring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

import io.github.mirotol.carebridge.fhir.FhirServerCheck;
import io.github.mirotol.carebridge.fhir.FhirServerState;
import io.github.mirotol.carebridge.hl7.ConfiguredSource;
import io.github.mirotol.carebridge.hl7.MessageParser;
import io.github.mirotol.carebridge.messaging.MessageCounts;
import io.github.mirotol.carebridge.messaging.QueueState;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

class MonitoringMetricsTest {

    private static final Instant NOW = Instant.parse("2026-12-23T12:00:00Z");
    private static final FhirServerState FHIR = new FhirServerState(true, NOW);

    private final SystemMonitor monitor = mock();
    private final MessageParser parser = mock();
    private final FhirServerCheck fhirServer = mock();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    @BeforeEach
    void bind() {
        when(parser.sources()).thenReturn(List.of(
                new ConfiguredSource("adt", Duration.ofHours(4)), new ConfiguredSource("lab", null)));
        when(fhirServer.state()).thenReturn(FHIR);
        when(monitor.look()).thenReturn(new SystemOverview(NOW,
                List.of(new SourceState("adt", NOW.minusSeconds(60), 14_400L, false, new MessageCounts(1, 2, 3, 4, 5)),
                        new SourceState("lab", null, null, false, MessageCounts.NONE),
                        // No longer in the settings, so it has no metric.
                        new SourceState("removed", NOW, null, false, new MessageCounts(9, 9, 9, 9, 9))),
                new MessageCounts(0, 6, 0, 0, 0), new QueueState(1, 2, 3, 4, NOW.minusSeconds(90)), FHIR));
        new MonitoringMetrics(monitor, parser, fhirServer).bindTo(registry);
    }

    @Test
    void hasTheNumbersOfTheOverview() {
        assertThat(value("carebridge.source.last.received.timestamp", "source", "adt"))
                .isEqualTo(NOW.getEpochSecond() - 60);
        assertThat(value("carebridge.source.silence.limit", "source", "adt")).isEqualTo(14_400);
        assertThat(value("carebridge.messages.last.day", "source", "adt", "outcome", "succeeded")).isEqualTo(1);
        assertThat(value("carebridge.messages.last.day", "source", "adt", "outcome", "rejected")).isEqualTo(2);
        assertThat(value("carebridge.messages.last.day", "source", "adt", "outcome", "failed")).isEqualTo(3);
        assertThat(value("carebridge.messages.last.day", "source", "adt", "outcome", "repeated")).isEqualTo(4);
        assertThat(value("carebridge.messages.last.day", "source", "adt", "outcome", "unfinished")).isEqualTo(5);
        assertThat(value("carebridge.messages.last.day", "source", "(unknown)", "outcome", "rejected")).isEqualTo(6);
        assertThat(value("carebridge.messages.unfinished", "state", "reading")).isEqualTo(1);
        assertThat(value("carebridge.messages.unfinished", "state", "retrying")).isEqualTo(2);
        assertThat(value("carebridge.messages.unfinished", "state", "waiting")).isEqualTo(3);
        assertThat(value("carebridge.messages.overdue")).isEqualTo(4);
        assertThat(value("carebridge.messages.oldest.unfinished.timestamp")).isEqualTo(NOW.getEpochSecond() - 90);
        assertThat(value("carebridge.database.reachable")).isEqualTo(1);
        assertThat(value("carebridge.fhir.server.reachable")).isEqualTo(1);
        verify(monitor, times(1)).look();
    }

    /** A rule that compares with "not a number" is never met, so a new source raises no alarm. */
    @Test
    void doesNotInventATimeForASourceThatHasNeverSentAnything() {
        assertThat(value("carebridge.source.last.received.timestamp", "source", "lab")).isNaN();
        assertThat(registry.find("carebridge.source.silence.limit").tag("source", "lab").gauge()).isNull();
    }

    @Test
    void hasNoNumbersWithoutTheDatabaseButSaysThatItIsDown() {
        when(monitor.look()).thenThrow(new DataAccessResourceFailureException("down"));

        assertThat(value("carebridge.database.reachable")).isZero();
        assertThat(value("carebridge.source.last.received.timestamp", "source", "adt")).isNaN();
        assertThat(value("carebridge.messages.overdue")).isNaN();
        assertThat(value("carebridge.fhir.server.reachable")).isEqualTo(1);
        // Each of them would otherwise wait for a connection.
        verify(monitor, times(1)).look();
    }

    @Test
    void saysWhetherTheFhirServerAnswers() {
        when(fhirServer.state()).thenReturn(new FhirServerState(null, null));
        assertThat(value("carebridge.fhir.server.reachable")).isNaN();

        when(fhirServer.state()).thenReturn(new FhirServerState(false, NOW));
        assertThat(value("carebridge.fhir.server.reachable")).isZero();
    }

    /** Labels are kept outside CareBridge. A new one needs a thought about what it can contain. */
    @Test
    void hasOnlyLabelsWithoutPatientData() {
        assertThat(registry.getMeters()).extracting(Meter::getId)
                .allSatisfy(id -> assertThat(id.getTags()).allSatisfy(tag ->
                        assertThat(tag.getKey()).isIn("source", "outcome", "state")));
    }

    private double value(String name, String... tags) {
        return registry.get(name).tags(tags).gauge().value();
    }
}
