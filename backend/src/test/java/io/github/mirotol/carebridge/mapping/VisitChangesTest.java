package io.github.mirotol.carebridge.mapping;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;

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
import io.github.mirotol.carebridge.hl7.ContactDetails;
import io.github.mirotol.carebridge.hl7.FieldValue;
import io.github.mirotol.carebridge.hl7.FieldValue.Absent;
import io.github.mirotol.carebridge.hl7.FieldValue.Deleted;
import io.github.mirotol.carebridge.hl7.FieldValue.Present;
import io.github.mirotol.carebridge.hl7.RaceAndEthnicity;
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

    /** The event says that the visit is not over, whatever the field says. Even an invalid time is no error. */
    @Test
    void opensTheVisitAgainIfTheDischargeIsCancelled() {
        for (FieldValue<String> end : List.of(NOTHING, REMOVED, at(END), at("20261319"))) {
            Encounter encounter = endedVisit();
            Admission cancelled = message(MessageType.DISCHARGE_CANCELLED, "I", at(START), end, at(END));

            if (end instanceof Present) {
                assertThat(map(cancelled).issues()).singleElement().satisfies(issue -> {
                    assertThat(issue.isError()).isFalse();
                    assertThat(issue.code()).isEqualTo(Code.INVALID_VALUE);
                    assertThat(issue.location()).isEqualTo("PV1-45");
                });
            } else {
                assertThat(map(cancelled).issues()).isEmpty();
            }
            assertThat(apply(cancelled, encounter)).isEmpty();

            assertThat(encounter.getStatus()).isEqualTo(EncounterStatus.INPROGRESS);
            assertThat(encounter.getPeriod().hasEnd()).isFalse();
            assertThat(startOf(encounter)).isEqualTo("2026-12-19T08:15:00-05:00");
        }
    }

    @Test
    void takesTheStatusFromThePatientClassIfTheDischargeIsCancelled() {
        Encounter ended = endedVisit();
        apply(message(MessageType.DISCHARGE_CANCELLED, "P", NOTHING, NOTHING), ended);
        assertThat(ended.getStatus()).isEqualTo(EncounterStatus.PLANNED);

        var unknown = new Encounter();
        apply(message(MessageType.DISCHARGE_CANCELLED, "I", at(START), NOTHING), unknown);
        assertThat(unknown.getStatus()).isEqualTo(EncounterStatus.INPROGRESS);
    }

    /** The event says that the visit does not take place, so it has no end, whatever the field says. */
    @Test
    void cancelsAVisitAndRemovesItsEnd() {
        for (FieldValue<String> end : List.of(NOTHING, REMOVED, at(END), at("20261319"))) {
            Admission cancelled = message(MessageType.ADMISSION_CANCELLED, "I", at(START), end);
            if (end instanceof Present) {
                assertThat(map(cancelled).issues()).singleElement()
                        .extracting(MessageIssue::isError, MessageIssue::code, MessageIssue::location)
                        .containsExactly(false, Code.INVALID_VALUE, "PV1-45");
            } else {
                assertThat(map(cancelled).issues()).isEmpty();
            }

            for (Encounter encounter : List.of(new Encounter(), endedVisit())) {
                assertThat(apply(cancelled, encounter)).isEmpty();
                assertCancelled(encounter);
                assertThat(startOf(encounter)).isEqualTo("2026-12-19T08:15:00-05:00");
            }
        }
    }

    @Test
    void changesOnlyTheOtherDataOfACancelledVisit() {
        for (MessageType type : List.of(MessageType.PATIENT_UPDATE, MessageType.DISCHARGE_CANCELLED)) {
            for (FieldValue<String> end : List.of(NOTHING, REMOVED)) {
                Encounter encounter = cancelledVisit();
                assertThat(apply(message(type, "E", NOTHING, end), encounter)).isEmpty();
                assertCancelled(encounter);
                assertThat(encounter.getClass_().getCode()).isEqualTo("EMER");
            }
        }

        Encounter encounter = cancelledVisit();
        assertThat(apply(message(MessageType.PATIENT_UPDATE, "E", NOTHING, at(END)), encounter)).singleElement()
                .extracting(MessageIssue::isError, MessageIssue::code, MessageIssue::location)
                .containsExactly(false, Code.CONFLICTING_STATUS, "PV1-45");
        assertCancelled(encounter);
    }

    @Test
    void bringsACancelledVisitBackOnlyWithANewerAdmission() {
        Encounter open = cancelledVisit();
        assertThat(apply(message(MessageType.ADMISSION, "P", at(START), NOTHING), open)).isEmpty();
        assertThat(open.getStatus()).isEqualTo(EncounterStatus.PLANNED);

        Encounter ended = cancelledVisit();
        assertThat(apply(message(MessageType.ADMISSION, "I", at(START), at(END)), ended)).isEmpty();
        assertThat(ended.getStatus()).isEqualTo(EncounterStatus.FINISHED);
        assertThat(endOf(ended)).isEqualTo("2026-12-19T16:40:00-05:00");

        Encounter outdated = cancelledVisit();
        assertThat(applyParts(message(MessageType.ADMISSION, "I", at(START), NOTHING), outdated)).isEmpty();
        assertCancelled(outdated);
    }

    /** A newer update has written the visit, so its class decides, and not the one in the late admission. */
    @Test
    void takesTheStatusFromTheKnownClassIfTheRestOfTheVisitIsOutdated() {
        Encounter encounter = cancelledVisit();
        apply(message(MessageType.PATIENT_UPDATE, "P", NOTHING, NOTHING), encounter);

        applyParts(message(MessageType.ADMISSION, "I", at(START), NOTHING), encounter, AdmissionPart.TAKES_PLACE);

        assertThat(encounter.getStatus()).isEqualTo(EncounterStatus.PLANNED);
        assertThat(encounter.getClass_().getCode()).isEqualTo("PRENC");
    }

    /** Nobody can tell which of the two is wrong. */
    @Test
    void refusesADischargeAndACancelledAdmissionThatContradictEachOther() {
        Encounter cancelled = cancelledVisit();
        assertContradiction(apply(message(MessageType.DISCHARGE, "I", at(START), at(END)), cancelled));
        assertCancelled(cancelled);

        // The discharge is newer, so DISCHARGE is missing.
        Encounter ended = endedVisit();
        Admission late = message(MessageType.ADMISSION_CANCELLED, "I", at(START), NOTHING);
        assertContradiction(applyParts(late, ended, AdmissionPart.TAKES_PLACE));
        assertThat(ended.getStatus()).isEqualTo(EncounterStatus.FINISHED);
        assertThat(endOf(ended)).isEqualTo("2026-12-19T16:40:00-05:00");
    }

    @Test
    void doesNotRefuseWhatIsOnlyOutdated() {
        Encounter cancelled = cancelledVisit();
        assertThat(applyParts(message(MessageType.DISCHARGE, "I", at(START), at(END)), cancelled)).isEmpty();
        assertCancelled(cancelled);

        Encounter ended = endedVisit();
        assertThat(applyParts(message(MessageType.ADMISSION_CANCELLED, "I", at(START), NOTHING), ended)).isEmpty();
        assertThat(ended.getStatus()).isEqualTo(EncounterStatus.FINISHED);
    }

    /** An update does not contradict the cancellation as a discharge does, but somebody should know of its time. */
    @Test
    void cancelsAVisitThatANewerUpdateHasEnded() {
        Encounter ended = endedVisit();

        assertThat(applyParts(message(MessageType.ADMISSION_CANCELLED, "I", at(START), NOTHING), ended,
                AdmissionPart.TAKES_PLACE, AdmissionPart.DISCHARGE)).singleElement()
                .extracting(MessageIssue::isError, MessageIssue::code, MessageIssue::location)
                .containsExactly(false, Code.CONFLICTING_STATUS, "PV1-45");
        assertCancelled(ended);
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

    /** As for birth dates: 2026-12-19 says less than 2026-12-19T08:15, but nothing else. */
    @Test
    void keepsAKnownTimeThatALessPreciseOneAgreesWith() {
        for (String day : List.of("20261219", "202612", "2026")) {
            Encounter encounter = endedVisit();

            assertThat(apply(message(MessageType.PATIENT_UPDATE, "I", at(day), NOTHING), encounter)).isEmpty();
            assertThat(apply(message(MessageType.PATIENT_UPDATE, "I", NOTHING, at(day)), encounter)).isEmpty();

            assertThat(encounter.getStatus()).isEqualTo(EncounterStatus.FINISHED);
            assertThat(startOf(encounter)).isEqualTo("2026-12-19T08:15:00-05:00");
            assertThat(endOf(encounter)).isEqualTo("2026-12-19T16:40:00-05:00");
        }
    }

    @Test
    void replacesAKnownTimeThatALessPreciseOneContradicts() {
        Encounter encounter = endedVisit();

        assertThat(apply(message(MessageType.PATIENT_UPDATE, "I", at("20261218"), NOTHING), encounter)).isEmpty();

        assertThat(startOf(encounter)).isEqualTo("2026-12-18");
        assertThat(endOf(encounter)).isEqualTo("2026-12-19T16:40:00-05:00");
    }

    /** The known end may be the only record of the discharge, so the new admission time gives way. */
    @Test
    void leavesOutAnAdmissionTimeThatCannotBeComparedWithTheKnownEnd() {
        var encounter = new Encounter();
        apply(message(MessageType.DISCHARGE, "I", NOTHING, at(END)), encounter);

        assertThat(apply(message(MessageType.PATIENT_UPDATE, "I", at("20261219"), NOTHING), encounter))
                .singleElement().extracting(MessageIssue::isError, MessageIssue::location)
                .containsExactly(false, "PV1-44");

        assertThat(encounter.getPeriod().hasStart()).isFalse();
        assertThat(endOf(encounter)).isEqualTo("2026-12-19T16:40:00-05:00");
        assertThat(encounter.getStatus()).isEqualTo(EncounterStatus.FINISHED);
    }

    /** A newer message has written the visit, but has said nothing about its end. */
    @Test
    void appliesOnlyTheEndIfTheRestOfTheVisitIsOutdated() {
        var encounter = new Encounter();
        apply(message(MessageType.ADMISSION, "E", at(START), NOTHING), encounter);

        Admission discharge = message(MessageType.DISCHARGE, "I", at("202612190700"), at(END));
        assertThat(applyParts(discharge, encounter, AdmissionPart.END)).isEmpty();

        assertThat(encounter.getStatus()).isEqualTo(EncounterStatus.FINISHED);
        assertThat(encounter.getClass_().getCode()).isEqualTo("EMER");
        assertThat(startOf(encounter)).isEqualTo("2026-12-19T08:15:00-05:00");
        assertThat(endOf(encounter)).isEqualTo("2026-12-19T16:40:00-05:00");

        var tooEarly = new Encounter();
        apply(message(MessageType.ADMISSION, "E", at(START), NOTHING), tooEarly);
        assertThat(applyParts(message(MessageType.DISCHARGE, "I", NOTHING, at("202612190800")), tooEarly,
                AdmissionPart.END))
                .singleElement().extracting(MessageIssue::isError, MessageIssue::location)
                .containsExactly(true, "PV1-45");
    }

    /** A newer message has said whether the visit has ended. Then the status follows from what is known. */
    @Test
    void appliesTheVisitWithoutItsEndIfTheEndIsOutdated() {
        var open = new Encounter();
        apply(message(MessageType.ADMISSION, "E", at(START), NOTHING), open);
        assertThat(applyParts(message(MessageType.DISCHARGE, "I", NOTHING, at(END)), open, AdmissionPart.VISIT)).isEmpty();
        assertThat(open.getStatus()).isEqualTo(EncounterStatus.INPROGRESS);
        assertThat(open.getClass_().getCode()).isEqualTo("IMP");
        assertThat(open.getPeriod().hasEnd()).isFalse();

        Encounter ended = endedVisit();
        assertThat(applyParts(message(MessageType.PATIENT_UPDATE, "I", NOTHING, REMOVED), ended, AdmissionPart.VISIT))
                .isEmpty();
        assertThat(ended.getStatus()).isEqualTo(EncounterStatus.FINISHED);
        assertThat(endOf(ended)).isEqualTo("2026-12-19T16:40:00-05:00");
    }

    /** HL7 v2.5.1, 3.4.3.45: PV1-45 is for a discharge at another time than the event. */
    @Test
    void takesTheDischargeTimeFromTheEventIfADischargeHasNoOther() {
        var encounter = new Encounter();
        Admission discharge = message(MessageType.DISCHARGE, "I", at(START), NOTHING, at(END));

        assertThat(map(discharge).issues()).isEmpty();
        apply(discharge, encounter);

        assertThat(encounter.getStatus()).isEqualTo(EncounterStatus.FINISHED);
        assertThat(endOf(encounter)).isEqualTo("2026-12-19T16:40:00-05:00");
    }

    @Test
    void usesTheEventOnlyForADischargeWithAnEmptyPv145() {
        var removed = new Encounter();
        Admission withoutEnd = message(MessageType.DISCHARGE, "I", at(START), REMOVED, at(END));
        assertThat(map(withoutEnd).issues()).singleElement().extracting(MessageIssue::location).isEqualTo("PV1-45");
        apply(withoutEnd, removed);
        assertThat(removed.getPeriod().hasEnd()).isFalse();

        var stated = new Encounter();
        apply(message(MessageType.DISCHARGE, "I", at(START), at("202612191700"), at(END)), stated);
        assertThat(endOf(stated)).isEqualTo("2026-12-19T17:00:00-05:00");

        var update = new Encounter();
        apply(message(MessageType.PATIENT_UPDATE, "I", at(START), NOTHING, at(END)), update);
        assertThat(update.getStatus()).isEqualTo(EncounterStatus.INPROGRESS);
        assertThat(update.getPeriod().hasEnd()).isFalse();
    }

    @Test
    void checksADischargeTimeFromTheEventLikeAnyOther() {
        assertThat(map(message(MessageType.DISCHARGE, "I", at(START), NOTHING, at("20261319"))).issues())
                .singleElement().extracting(MessageIssue::isError, MessageIssue::location)
                .containsExactly(true, "EVN-6");
        assertThat(apply(message(MessageType.DISCHARGE, "I", at(START), NOTHING, at("202612190800")), new Encounter()))
                .singleElement().extracting(MessageIssue::isError, MessageIssue::location)
                .containsExactly(true, "EVN-6");
    }

    private static Encounter endedVisit() {
        var encounter = new Encounter();
        apply(message(MessageType.DISCHARGE, "I", at(START), at(END)), encounter);
        return encounter;
    }

    private static Encounter cancelledVisit() {
        var encounter = new Encounter();
        apply(message(MessageType.ADMISSION_CANCELLED, "I", at(START), NOTHING), encounter);
        return encounter;
    }

    private static void assertCancelled(Encounter encounter) {
        assertThat(encounter.getStatus()).isEqualTo(EncounterStatus.CANCELLED);
        assertThat(encounter.getPeriod().hasEnd()).isFalse();
    }

    private static void assertContradiction(List<MessageIssue> issues) {
        assertThat(issues).singleElement()
                .extracting(MessageIssue::isError, MessageIssue::code, MessageIssue::location)
                .containsExactly(true, Code.CONFLICTING_STATUS, "PV1");
    }

    private static List<MessageIssue> apply(Admission message, Encounter encounter) {
        return map(message).changes().visit().applyTo(encounter, new Reference("Patient/1"));
    }

    private static List<MessageIssue> applyParts(Admission message, Encounter encounter, AdmissionPart... parts) {
        return map(message).changes().visit().applyTo(encounter, new Reference("Patient/1"), Set.of(parts));
    }

    private static MappedAdmission map(Admission message) {
        return AdmissionMapper.map(message, Instant.parse("2026-12-19T22:00:00Z"));
    }

    private static Admission message(
            MessageType type, String patientClass, FieldValue<String> start, FieldValue<String> end) {
        return message(type, patientClass, start, end, NOTHING);
    }

    /** @param event EVN-6, when the event happened */
    private static Admission message(MessageType type, String patientClass, FieldValue<String> start,
            FieldValue<String> end, FieldValue<String> event) {
        return new Admission(type, at("20261219165000"), MRN, new Absent<>(), NOTHING, NOTHING,
                ContactDetails.NOT_MENTIONED, RaceAndEthnicity.NOT_MENTIONED,
                VISIT, patientClass, NOTHING, start, end, event, ZoneId.of("America/New_York"));
    }

    private static Admission update(FieldValue<String> start, FieldValue<String> end) {
        return new Admission(MessageType.PATIENT_UPDATE, at("20261219165000"), MRN, new Absent<>(), NOTHING, NOTHING,
                ContactDetails.NOT_MENTIONED, RaceAndEthnicity.NOT_MENTIONED,
                null, null, NOTHING, start, end, NOTHING, ZoneId.of("America/New_York"));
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
