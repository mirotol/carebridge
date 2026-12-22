package io.github.mirotol.carebridge.ingestion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Reference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.github.mirotol.carebridge.fhir.AdmissionWriter;
import io.github.mirotol.carebridge.fhir.LabResultsWriter;
import io.github.mirotol.carebridge.fhir.PatientMergeWriter;
import io.github.mirotol.carebridge.fhir.UcumUnits;
import io.github.mirotol.carebridge.hl7.Admission;
import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.hl7.ContactDetails;
import io.github.mirotol.carebridge.hl7.FieldValue;
import io.github.mirotol.carebridge.hl7.FieldValue.Absent;
import io.github.mirotol.carebridge.hl7.FieldValue.Deleted;
import io.github.mirotol.carebridge.hl7.FieldValue.Present;
import io.github.mirotol.carebridge.hl7.MessageParser;
import io.github.mirotol.carebridge.hl7.ParsedMessage;
import io.github.mirotol.carebridge.hl7.RaceAndEthnicity;
import io.github.mirotol.carebridge.mapping.AdmissionChanges;
import io.github.mirotol.carebridge.mapping.AdmissionPart;
import io.github.mirotol.carebridge.messaging.Claim;
import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageStatus;
import io.github.mirotol.carebridge.messaging.MessageStore;
import io.github.mirotol.carebridge.messaging.MessageType;
import io.github.mirotol.carebridge.messaging.PatientWrites;
import io.github.mirotol.carebridge.messaging.Reading;

/**
 * Events for one visit must leave the same visit behind in whichever order they arrive, if EVN-2 says when each was
 * recorded. Runs the real rules on a visit in memory. The database's part, finding out what is overtaken, is
 * repeated here in the simplest form; the integration tests check the real one.
 */
class EventOrderTest {

    /**
     * What a hospital can send about a visit. The name is the event, and what PV1-45 says if that matters. A discharge
     * without a time is not here: it keeps a known end, but a late message with that end is overtaken by it.
     */
    private enum Event {
        A01(MessageType.ADMISSION, new Absent<>()),
        A01_WITH_END(MessageType.ADMISSION, new Present<>("")),
        A03(MessageType.DISCHARGE, new Present<>("")),
        A08(MessageType.PATIENT_UPDATE, new Absent<>()),
        A08_WITH_END(MessageType.PATIENT_UPDATE, new Present<>("")),
        A08_REMOVING_END(MessageType.PATIENT_UPDATE, new Deleted<>()),
        A11(MessageType.ADMISSION_CANCELLED, new Absent<>()),
        A13(MessageType.DISCHARGE_CANCELLED, new Absent<>());

        private final MessageType type;
        private final FieldValue<String> end;

        Event(MessageType type, FieldValue<String> end) {
            this.type = type;
            this.end = end;
        }
    }

    /** Each message has a class and an end of its own, so the visit shows which was used. Each gives another status. */
    private static final String[] CLASSES = {"I", "U", "P"};

    /** @param recorded the place of the message among all of them by EVN-2, from 0 */
    private record Sent(Event event, int recorded) {

        Admission toAdmission() {
            FieldValue<String> end = event.end instanceof Present
                    ? new Present<>("20261219164" + recorded)
                    : event.end;
            return new Admission(event.type, new Present<>("20261219170" + recorded),
                    new AssignedIdentifier("https://a.example/mrn", "1"),
                    new Absent<>(), new Absent<>(), new Absent<>(), ContactDetails.NOT_MENTIONED,
                    RaceAndEthnicity.NOT_MENTIONED,
                    new AssignedIdentifier("https://a.example/visit", "2"), CLASSES[recorded], new Absent<>(),
                    new Present<>("202612190815"), end, new Absent<>(), ZoneId.of("America/New_York"));
        }
    }

    /** What is left after some messages. */
    private record Outcome(String visit, List<Sent> rejected) {
    }

    private final MessageStore store = mock(withSettings().stubOnly());
    private final MessageParser parser = mock(withSettings().stubOnly());
    private final AdmissionWriter writer = mock(withSettings().stubOnly());
    private final MessageProcessor processor = new MessageProcessor(
            store, parser, writer, mock(PatientMergeWriter.class), mock(LabResultsWriter.class), mock(UcumUnits.class),
            new RetryProperties(
                    Duration.ofSeconds(1), Duration.ofMinutes(5), Duration.ofSeconds(10), Duration.ofMinutes(15), 5));

    private final List<PatientWrites> used = new ArrayList<>();
    /** The message that is being processed. */
    private Sent current;
    private PatientWrites currentWrites;
    private Encounter visit;

    @BeforeEach
    void keepTheVisitInMemory() {
        when(parser.parse(any())).thenAnswer(
                call -> new ParsedMessage("hospital-a", "MSG1", current.toAdmission(), List.of()));
        when(store.recordReading(any(), any(), any(), any(), any(), any())).thenAnswer(call -> {
            currentWrites = call.getArgument(4);
            return new Reading(message(MessageStatus.RECEIVED), overtaken(currentWrites));
        });
        when(store.recordSuccess(any(), any())).thenAnswer(call -> {
            used.add(currentWrites);
            return message(MessageStatus.SUCCEEDED);
        });
        when(store.recordRejection(any(), any())).thenReturn(message(MessageStatus.REJECTED));
        when(writer.write(any(), any())).thenAnswer(call -> write(call.getArgument(0), call.getArgument(1)));
    }

    /**
     * Every pair, in both orders of recording. The only two that contradict each other are a cancelled admission and
     * a newer discharge: whichever arrives last is rejected.
     */
    @ParameterizedTest
    @MethodSource
    void twoEventsGiveTheSameVisitInEitherOrder(Event first, Event second) {
        var older = new Sent(first, 0);
        var newer = new Sent(second, 1);
        Outcome inOrder = receive(List.of(older, newer));
        Outcome reversed = receive(List.of(newer, older));

        if (first == Event.A11 && second == Event.A03) {
            assertThat(inOrder.visit()).startsWith("CANCELLED");
            assertThat(inOrder.rejected()).containsExactly(newer);
            assertThat(reversed.visit()).startsWith("FINISHED");
            assertThat(reversed.rejected()).containsExactly(older);
        } else {
            assertThat(reversed).isEqualTo(inOrder);
            assertThat(inOrder.rejected()).isEmpty();
        }
    }

    /**
     * Every three events, in all six orders. Left out are those with a contradiction, see above, and one more case: an
     * update with a discharge time and an admission that are both newer than a cancelled admission. If the update
     * meets the cancelled visit, its time is not used, and it is gone when the admission brings the visit back. ADR 25
     * accepts that. The message has a warning then.
     */
    @ParameterizedTest
    @MethodSource
    void threeEventsGiveTheSameVisitInEveryOrder(Event first, Event second, Event third) {
        List<Sent> recorded = List.of(new Sent(first, 0), new Sent(second, 1), new Sent(third, 2));
        Outcome expected = receive(recorded);

        assertThat(expected.rejected()).isEmpty();
        assertThat(permutations(recorded)).allSatisfy(order -> assertThat(receive(order)).isEqualTo(expected));
    }

    /** The patient was admitted again and then discharged. Only a discharge that comes too early is lost, visibly. */
    @Test
    void endsAVisitThatWasBroughtBackUnlessTheDischargeOvertakesTheAdmission() {
        var cancelled = new Sent(Event.A11, 0);
        var admitted = new Sent(Event.A01, 1);
        var discharged = new Sent(Event.A03, 2);

        for (List<Sent> order : permutations(List.of(cancelled, admitted, discharged))) {
            Outcome outcome = receive(order);
            if (order.equals(List.of(cancelled, discharged, admitted))) {
                assertThat(outcome.rejected()).containsExactly(discharged);
                assertThat(outcome.visit()).startsWith("UNKNOWN");
            } else {
                assertThat(outcome.visit()).as("%s", order).startsWith("FINISHED");
            }
        }
    }

    static Stream<Arguments> twoEventsGiveTheSameVisitInEitherOrder() {
        return sequences(2).stream().map(events -> Arguments.of(events.toArray()));
    }

    static Stream<Arguments> threeEventsGiveTheSameVisitInEveryOrder() {
        return sequences(3).stream()
                .filter(events -> !events.contains(Event.A11) || !isLeftOut(after(Event.A11, events)))
                .map(events -> Arguments.of(events.toArray()));
    }

    private static boolean isLeftOut(List<Event> newer) {
        return newer.contains(Event.A03) || newer.contains(Event.A08_WITH_END)
                && (newer.contains(Event.A01) || newer.contains(Event.A01_WITH_END));
    }

    /** What was recorded after the first event of this kind. */
    private static List<Event> after(Event event, List<Event> events) {
        return events.subList(events.indexOf(event) + 1, events.size());
    }

    private static List<List<Event>> sequences(int length) {
        if (length == 0) {
            return List.of(List.of());
        }
        return sequences(length - 1).stream()
                .flatMap(start -> Arrays.stream(Event.values()).map(next -> plus(start, next)))
                .toList();
    }

    private static List<List<Sent>> permutations(List<Sent> messages) {
        if (messages.isEmpty()) {
            return List.of(List.of());
        }
        return messages.stream()
                .flatMap(last -> permutations(messages.stream().filter(other -> other != last).toList()).stream()
                        .map(start -> plus(start, last)))
                .toList();
    }

    private static <T> List<T> plus(List<T> start, T next) {
        return Stream.concat(start.stream(), Stream.of(next)).toList();
    }

    /** Lets the messages arrive in this order, for a visit that nobody knows yet. */
    private Outcome receive(List<Sent> messages) {
        used.clear();
        visit = null;
        var rejected = new ArrayList<Sent>();
        for (Sent message : messages) {
            current = message;
            var claim = new Claim(UUID.randomUUID(), 1, 0, Instant.parse("2026-12-20T00:00:00Z"), new byte[0]);
            if (processor.process(claim).status() == MessageStatus.REJECTED) {
                rejected.add(message);
            }
        }
        return new Outcome("%s, class %s, from %s to %s".formatted(visit.getStatus(), visit.getClass_().getCode(),
                visit.getPeriod().getStartElement().getValueAsString(),
                visit.getPeriod().getEndElement().getValueAsString()), rejected);
    }

    private Set<String> overtaken(PatientWrites writes) {
        return writes.keys().stream()
                .filter(key -> used.stream().anyMatch(other -> other.keys().contains(key)
                        && other.recordedAt().start().isAfter(writes.recordedAt().start())))
                .collect(Collectors.toSet());
    }

    private List<MessageIssue> write(AdmissionChanges changes, Set<AdmissionPart> parts) {
        Encounter changed = visit == null ? new Encounter() : visit.copy();
        List<MessageIssue> issues = changes.visit().applyTo(changed, new Reference("Patient/1"), parts);
        if (issues.stream().noneMatch(MessageIssue::isError)) {
            visit = changed;
        }
        return issues;
    }

    private static InboundMessage message(MessageStatus status) {
        return new InboundMessage(UUID.randomUUID(), status, Instant.EPOCH, null, null, null, null, List.of());
    }
}
