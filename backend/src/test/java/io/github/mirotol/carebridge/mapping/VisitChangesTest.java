package io.github.mirotol.carebridge.mapping;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Encounter.EncounterStatus;
import org.hl7.fhir.r4.model.Reference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import io.github.mirotol.carebridge.hl7.Admission;
import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.hl7.FieldValue;
import io.github.mirotol.carebridge.hl7.FieldValue.Absent;
import io.github.mirotol.carebridge.hl7.FieldValue.Deleted;
import io.github.mirotol.carebridge.hl7.FieldValue.Present;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageIssue.Code;
import io.github.mirotol.carebridge.messaging.MessageType;

/** When a visit ends, and what can open it again. */
class VisitChangesTest {

    private static final AssignedIdentifier MRN = new AssignedIdentifier("https://a.example/mrn", "12345");
    private static final AssignedIdentifier VISIT = new AssignedIdentifier("https://a.example/visit", "V9001");
    private static final FieldValue<String> NOTHING = new Absent<>();
    private static final FieldValue<String> REMOVED = new Deleted<>();
    private static final String START = "202612190815";
    private static final String END = "202612191640";

    @ParameterizedTest
    @EnumSource(value = MessageType.class, names = {"ADMISSION", "PATIENT_UPDATE", "DISCHARGE"})
    void endsTheVisitIfThereIsADischargeTime(MessageType type) {
        var encounter = new Encounter();

        assertThat(apply(message(type, "I", at(START), at(END)), encounter)).isEmpty();

        assertThat(encounter.getStatus()).isEqualTo(EncounterStatus.FINISHED);
        assertThat(encounter.getClass_().getCode()).isEqualTo("IMP");
        assertThat(startOf(encounter)).isEqualTo("2026-12-19T08:15:00-05:00");
        assertThat(endOf(encounter)).isEqualTo("2026-12-19T16:40:00-05:00");
    }

    @Test
    void takesTheStatusFromThePatientClassUntilThen() {
        var encounter = new Encounter();

        apply(message(MessageType.PATIENT_UPDATE, "P", at(START), NOTHING), encounter);
        assertThat(encounter.getStatus()).isEqualTo(EncounterStatus.PLANNED);

        apply(message(MessageType.PATIENT_UPDATE, "I", at(START), NOTHING), encounter);
        assertThat(encounter.getStatus()).isEqualTo(EncounterStatus.INPROGRESS);
        assertThat(encounter.getPeriod().hasEnd()).isFalse();
    }

    @ParameterizedTest
    @EnumSource(value = MessageType.class, names = {"ADMISSION", "PATIENT_UPDATE", "DISCHARGE"})
    void staysEndedIfALaterMessageDoesNotMentionTheEnd(MessageType type) {
        Encounter encounter = endedVisit();

        apply(message(type, "E", NOTHING, NOTHING), encounter);

        assertThat(encounter.getStatus()).isEqualTo(EncounterStatus.FINISHED);
        assertThat(endOf(encounter)).isEqualTo("2026-12-19T16:40:00-05:00");
        assertThat(encounter.getClass_().getCode()).as("the rest is used").isEqualTo("EMER");
    }

    @Test
    void opensTheVisitAgainIfTheEndIsRemoved() {
        Encounter encounter = endedVisit();

        assertThat(apply(message(MessageType.PATIENT_UPDATE, "I", NOTHING, REMOVED), encounter)).isEmpty();

        assertThat(encounter.getStatus()).isEqualTo(EncounterStatus.INPROGRESS);
        assertThat(encounter.getPeriod().hasEnd()).isFalse();
        assertThat(encounter.getPeriod().hasStart()).isTrue();
    }

    /** The event says that the visit is over, whatever the field says. */
    @Test
    void endsTheVisitWithoutATimeIfADischargeHasNone() {
        for (FieldValue<String> none : List.of(NOTHING, REMOVED)) {
            var encounter = new Encounter();
            Admission discharge = message(MessageType.DISCHARGE, "I", at(START), none);

            assertThat(map(discharge).issues()).singleElement().satisfies(issue -> {
                assertThat(issue.isError()).isFalse();
                assertThat(issue.code()).isEqualTo(Code.MISSING_VALUE);
                assertThat(issue.location()).isEqualTo("PV1-45");
            });
            apply(discharge, encounter);
            assertThat(encounter.getStatus()).isEqualTo(EncounterStatus.FINISHED);
            assertThat(encounter.getPeriod().hasEnd()).isFalse();

            apply(message(MessageType.PATIENT_UPDATE, "I", at(START), NOTHING), encounter);
            assertThat(encounter.getStatus()).as("a later message says nothing").isEqualTo(EncounterStatus.FINISHED);

            apply(message(MessageType.PATIENT_UPDATE, "I", at(START), at(END)), encounter);
            assertThat(endOf(encounter)).isEqualTo("2026-12-19T16:40:00-05:00");
        }
    }

    @ParameterizedTest
    @CsvSource({
            "202612190815, 202612190814",
            "202612190815, 20261218",
            "202612190815, 202611",
            "20261219,     202612182359",
            // Later by the clock on the wall, but not in fact.
            "202612190815-0500, 202612190900+0100"})
    void refusesAVisitThatEndsBeforeItStarts(String start, String end) {
        assertThat(apply(message(MessageType.DISCHARGE, "I", at(start), at(end)), new Encounter()))
                .singleElement().satisfies(issue -> {
                    assertThat(issue.isError()).isTrue();
                    assertThat(issue.code()).isEqualTo(Code.INVALID_VALUE);
                    assertThat(issue.location()).isEqualTo("PV1-45");
                    assertThat(issue.description()).doesNotContain("2026");
                });
    }

    @Test
    void comparesWithTheTimesThatWereKnownBefore() {
        assertThat(apply(message(MessageType.DISCHARGE, "I", NOTHING, at("202612180900")), endedVisit()))
                .singleElement().extracting(MessageIssue::isError, MessageIssue::location)
                .containsExactly(true, "PV1-45");
        assertThat(apply(message(MessageType.PATIENT_UPDATE, "I", at("202612200900"), NOTHING), endedVisit()))
                .singleElement().extracting(MessageIssue::isError, MessageIssue::location)
                .containsExactly(true, "PV1-44");
    }

    @ParameterizedTest
    @CsvSource({
            "202612190815, 202612190815, 2026-12-19T08:15:00-05:00",
            "202612190815, 20261221,     2026-12-21",
            "20261219,     20261219,     2026-12-19",
            "20261219,     202612210900, 2026-12-21T09:00:00-05:00",
            "202612190815, 2027,         2027"})
    void keepsADischargeTimeThatIsCertainlyNotTooEarly(String start, String end, String expected) {
        var encounter = new Encounter();

        assertThat(apply(message(MessageType.DISCHARGE, "I", at(start), at(end)), encounter)).isEmpty();

        assertThat(endOf(encounter)).isEqualTo(expected);
    }

    /** The message is right, but FHIR would refuse the period. A day in UTC is not always the day in the hospital. */
    @ParameterizedTest
    @CsvSource({
            "202612190815, 20261219",
            "202612190815, 202612",
            "20261219,     202612191640",
            "202612192330, 20261220",
            "202612192330, 20261219"})
    void endsTheVisitWithoutATimeIfFhirCannotCompareTheTwo(String start, String end) {
        var encounter = new Encounter();

        assertThat(apply(message(MessageType.PATIENT_UPDATE, "I", at(start), at(end)), encounter))
                .singleElement().satisfies(issue -> {
                    assertThat(issue.isError()).isFalse();
                    assertThat(issue.location()).isEqualTo("PV1-45");
                });

        assertThat(encounter.getStatus()).isEqualTo(EncounterStatus.FINISHED);
        assertThat(encounter.getPeriod().hasStart()).isTrue();
        assertThat(encounter.getPeriod().hasEnd()).isFalse();
    }

    @Test
    void leavesTimesAloneThatTheMessageDoesNotMention() {
        Encounter strange = endedVisit();
        strange.getPeriod().setEndElement(new DateTimeType("2026-12-19"));

        assertThat(apply(message(MessageType.PATIENT_UPDATE, "I", NOTHING, NOTHING), strange)).isEmpty();

        assertThat(endOf(strange)).isEqualTo("2026-12-19");
    }

    @Test
    void rejectsADischargeTimeThatIsNotOne() {
        assertThat(map(message(MessageType.DISCHARGE, "I", at(START), at("20261319"))).issues())
                .singleElement().extracting(MessageIssue::isError, MessageIssue::location)
                .containsExactly(true, "PV1-45");
    }

    @Test
    void saysIfVisitDataCannotBeUsedWithoutAVisitNumber() {
        MappedAdmission nothingLost = map(update(NOTHING, NOTHING));
        assertThat(nothingLost.changes().visit()).isNull();
        assertThat(nothingLost.issues()).isEmpty();

        for (Admission update : List.of(update(at(START), NOTHING), update(NOTHING, at(END)))) {
            assertThat(map(update).changes().visit()).isNull();
            assertThat(map(update).issues()).singleElement().extracting(MessageIssue::isError, MessageIssue::location)
                    .containsExactly(false, "PV1-19");
        }
    }

    private static Encounter endedVisit() {
        var encounter = new Encounter();
        apply(message(MessageType.DISCHARGE, "I", at(START), at(END)), encounter);
        return encounter;
    }

    private static List<MessageIssue> apply(Admission message, Encounter encounter) {
        return map(message).changes().visit().applyTo(encounter, new Reference("Patient/1"));
    }

    private static MappedAdmission map(Admission message) {
        return AdmissionMapper.map(message, Instant.parse("2026-12-19T22:00:00Z"));
    }

    private static Admission message(
            MessageType type, String patientClass, FieldValue<String> start, FieldValue<String> end) {
        return new Admission(type, at("20261219165000"), MRN, new Absent<>(), NOTHING, NOTHING,
                VISIT, patientClass, NOTHING, start, end, ZoneId.of("America/New_York"));
    }

    private static Admission update(FieldValue<String> start, FieldValue<String> end) {
        return new Admission(MessageType.PATIENT_UPDATE, at("20261219165000"), MRN, new Absent<>(), NOTHING, NOTHING,
                null, null, NOTHING, start, end, ZoneId.of("America/New_York"));
    }

    private static FieldValue<String> at(String time) {
        return new Present<>(time);
    }

    private static String startOf(Encounter encounter) {
        return encounter.getPeriod().getStartElement().getValueAsString();
    }

    private static String endOf(Encounter encounter) {
        return encounter.getPeriod().getEndElement().getValueAsString();
    }
}
