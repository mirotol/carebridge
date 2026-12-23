package io.github.mirotol.carebridge.monitoring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import io.github.mirotol.carebridge.fhir.FhirServerCheck;
import io.github.mirotol.carebridge.fhir.FhirServerState;
import io.github.mirotol.carebridge.hl7.ConfiguredSource;
import io.github.mirotol.carebridge.hl7.MessageParser;
import io.github.mirotol.carebridge.messaging.CountsBySource;
import io.github.mirotol.carebridge.messaging.MessageCounts;
import io.github.mirotol.carebridge.messaging.MessageStatistics;
import io.github.mirotol.carebridge.messaging.QueueState;

class SystemMonitorTest {

    private static final Instant NOW = Instant.parse("2026-12-23T12:00:00Z");
    private static final QueueState QUEUE = new QueueState(1, 2, 3, 0, NOW.minusSeconds(60));
    private static final FhirServerState FHIR = new FhirServerState(false, NOW.minusSeconds(30));
    private static final MessageCounts REJECTED_ONLY = new MessageCounts(0, 5, 0, 0, 0);

    private final MessageStatistics messages = mock();
    private final MessageParser parser = mock();
    private final FhirServerCheck fhirServer = mock();

    @BeforeEach
    void answer() {
        when(messages.now()).thenReturn(NOW);
        when(messages.findLastReceivedAt(any())).thenReturn(Optional.empty());
        when(messages.countBySourceSince(NOW.minus(Duration.ofHours(24)))).thenReturn(new CountsBySource(Map.of(), MessageCounts.NONE));
        when(messages.findQueueState(any())).thenReturn(QUEUE);
        when(fhirServer.state()).thenReturn(FHIR);
    }

    @ParameterizedTest
    @CsvSource({"PT0S, false", "PT3H59M59S, false", "PT4H, false", "PT4H0.001S, true", "P20D, true"})
    void callsASourceSilentOnceItsLimitHasPassed(Duration sinceLastMessage, boolean silent) {
        when(messages.findLastReceivedAt("adt")).thenReturn(Optional.of(NOW.minus(sinceLastMessage)));

        SourceState source = look(new ConfiguredSource("adt", Duration.ofHours(4))).sources().getFirst();

        assertThat(source.silent()).isEqualTo(silent);
        assertThat(source.lastReceivedAt()).isEqualTo(NOW.minus(sinceLastMessage));
        assertThat(source.silenceLimitSeconds()).isEqualTo(4 * 60 * 60);
    }

    @Test
    void doesNotCallASourceSilentThatHasNeverSentAnything() {
        assertThat(look(new ConfiguredSource("adt", Duration.ofHours(4))).sources()).containsExactly(
                new SourceState("adt", null, 4 * 60 * 60L, false, MessageCounts.NONE));
    }

    @Test
    void doesNotJudgeASourceWithoutALimit() {
        when(messages.findLastReceivedAt("adt")).thenReturn(Optional.of(NOW.minus(Duration.ofDays(100))));

        assertThat(look(new ConfiguredSource("adt", null)).sources()).containsExactly(
                new SourceState("adt", NOW.minus(Duration.ofDays(100)), null, false, MessageCounts.NONE));
    }

    /** The connection works, so the source is not silent. Its numbers show that something else is wrong. */
    @Test
    void doesNotTakeRejectedMessagesForSilence() {
        when(messages.findLastReceivedAt("adt")).thenReturn(Optional.of(NOW.minusSeconds(1)));
        when(messages.countBySourceSince(any())).thenReturn(
                new CountsBySource(Map.of("adt", REJECTED_ONLY), MessageCounts.NONE));

        SourceState source = look(new ConfiguredSource("adt", Duration.ofHours(4))).sources().getFirst();

        assertThat(source.silent()).isFalse();
        assertThat(source.lastDay()).isEqualTo(REJECTED_ONLY);
    }

    @Test
    void showsMessagesFromUnknownSourcesApart() {
        when(messages.countBySourceSince(any())).thenReturn(new CountsBySource(Map.of(), REJECTED_ONLY));

        SystemOverview overview = look(new ConfiguredSource("adt", null));

        assertThat(overview.unknownSource()).isEqualTo(REJECTED_ONLY);
        assertThat(overview.sources()).extracting(SourceState::name).containsExactly("adt");
    }

    @Test
    void listsSourcesByNameWithOneThatWasRemovedFromTheSettings() {
        when(messages.countBySourceSince(any())).thenReturn(
                new CountsBySource(Map.of("removed", REJECTED_ONLY), MessageCounts.NONE));
        when(messages.findLastReceivedAt("removed")).thenReturn(Optional.of(NOW.minusSeconds(60)));

        SystemOverview overview = look(new ConfiguredSource("z", null), new ConfiguredSource("adt", null));

        assertThat(overview.sources()).extracting(SourceState::name).containsExactly("adt", "removed", "z");
        assertThat(overview.sources().get(1)).isEqualTo(
                new SourceState("removed", NOW.minusSeconds(60), null, false, REJECTED_ONLY));
        assertThat(overview.queue()).isEqualTo(QUEUE);
        assertThat(overview.fhirServer()).isEqualTo(FHIR);
        assertThat(overview.asOf()).isEqualTo(NOW);
    }

    private SystemOverview look(ConfiguredSource... sources) {
        when(parser.sources()).thenReturn(List.copyOf(Arrays.asList(sources)));
        return new SystemMonitor(messages, parser, fhirServer).look();
    }
}
