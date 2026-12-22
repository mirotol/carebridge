package io.github.mirotol.carebridge.fhir;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.hl7.fhir.r4.model.CodeType;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Enumerations.AdministrativeGender;
import org.hl7.fhir.r4.model.HumanName;
import org.hl7.fhir.r4.model.HumanName.NameUse;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Observation.ObservationStatus;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.hl7.fhir.r4.model.StringType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import ca.uhn.fhir.context.FhirContext;
import io.github.mirotol.carebridge.hl7.Admission;
import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.hl7.ContactDetails;
import io.github.mirotol.carebridge.hl7.FieldValue;
import io.github.mirotol.carebridge.hl7.FieldValue.Absent;
import io.github.mirotol.carebridge.hl7.FieldValue.Deleted;
import io.github.mirotol.carebridge.hl7.FieldValue.Present;
import io.github.mirotol.carebridge.hl7.LabMessages;
import io.github.mirotol.carebridge.hl7.PersonName;
import io.github.mirotol.carebridge.mapping.AdmissionChanges;
import io.github.mirotol.carebridge.mapping.AdmissionMapper;
import io.github.mirotol.carebridge.mapping.AdmissionPart;
import io.github.mirotol.carebridge.mapping.LabResultsMapper;
import io.github.mirotol.carebridge.mapping.MappedAdmission;
import io.github.mirotol.carebridge.mapping.ObservationChanges;
import io.github.mirotol.carebridge.mapping.ResultRules;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageType;

/**
 * What a resource says about a value that is missing, message after message (ADR 28). Every version of it has to
 * follow US Core, the one that we claim and the current one.
 */
class MissingValuesTest {

    private static final FhirContext CONTEXT = FhirContext.forR4();
    private static final List<ResourceValidator> VALIDATORS = List.of(new ResourceValidator(CONTEXT),
            new ResourceValidator(CONTEXT, "us-core/hl7.fhir.us.core-9.0.0.tgz"));

    private static final String EXTENSION = "http://hl7.org/fhir/StructureDefinition/data-absent-reason";
    private static final String REASONS = "http://terminology.hl7.org/CodeSystem/data-absent-reason";
    private static final Reference PATIENT = new Reference("Patient/1");

    private static final FieldValue<PersonName> NO_NAME = new Absent<>();
    private static final FieldValue<PersonName> ADA = new Present<>(new PersonName("Example", "Ada", null, null, null));
    private static final FieldValue<String> NOTHING = new Absent<>();
    private static final FieldValue<String> REMOVED = new Deleted<>();

    @Test
    void marksTheNameAndTheGenderOfANewPatientAsUnknown() {
        var patient = new Patient();

        assertThat(apply(patient, NO_NAME, NOTHING)).containsExactly("MISSING_VALUE PID-5", "MISSING_VALUE PID-8");

        assertThat(CONTEXT.newJsonParser().encodeResourceToString(patient)).contains(
                "\"name\":[{\"extension\":[{\"url\":\"" + EXTENSION + "\",\"valueCode\":\"unknown\"}]}]",
                "\"gender\":\"unknown\"");
        // Until somebody sends the values, there is nothing new to say.
        assertNoChange(patient, NO_NAME, NOTHING);
        assertNoChange(patient, new Deleted<>(), REMOVED);
        assertThat(applyWithBirthDate(patient, NO_NAME, NOTHING)).isEmpty();
        assertUnknown(patient);
    }

    @Test
    void replacesThePlaceholdersOfAPatientAndBringsThemBack() {
        var patient = new Patient();
        apply(patient, NO_NAME, NOTHING);

        assertThat(apply(patient, ADA, new Present<>("F"))).isEmpty();
        assertKnown(patient);

        // A message that does not mention them, also if it changes something else.
        assertNoChange(patient, NO_NAME, NOTHING);
        assertThat(applyWithBirthDate(patient, NO_NAME, NOTHING)).isEmpty();
        assertKnown(patient);

        assertThat(apply(patient, new Deleted<>(), REMOVED))
                .containsExactly("MISSING_VALUE PID-5", "MISSING_VALUE PID-8");
        assertUnknown(patient);
    }

    /** The sender said "unknown", so nothing is missing. */
    @Test
    void doesNotWarnIfTheSenderSaysUnknown() {
        var patient = new Patient();

        assertThat(apply(patient, ADA, new Present<>("U"))).isEmpty();

        assertThat(patient.getGender()).isEqualTo(AdministrativeGender.UNKNOWN);
    }

    @Test
    void warnsOnceAboutACodeThatItDoesNotUnderstand() {
        var patient = new Patient();

        assertThat(apply(patient, ADA, new Present<>("X"))).containsExactly("UNKNOWN_CODE PID-8");

        assertThat(patient.getGender()).isEqualTo(AdministrativeGender.UNKNOWN);
        apply(patient, ADA, new Present<>("M"));
        assertThat(apply(patient, ADA, new Present<>("X"))).containsExactly("UNKNOWN_CODE PID-8");
        assertThat(patient.getGender()).isEqualTo(AdministrativeGender.MALE);
    }

    @Test
    void needsNoPlaceholderIfThereIsAnotherName() {
        var patient = new Patient();
        apply(patient, ADA, new Present<>("F"));
        patient.addName().setUse(NameUse.MAIDEN).setFamily("Maiden");

        assertThat(apply(patient, new Deleted<>(), NOTHING)).isEmpty();

        assertThat(patient.getName()).extracting(HumanName::getFamily).containsExactly("Maiden");
    }

    @Test
    void dropsThePlaceholderIfSomebodyElseHasAddedAName() {
        var patient = new Patient();
        apply(patient, NO_NAME, new Present<>("F"));
        patient.addName().setUse(NameUse.MAIDEN).setFamily("Maiden");

        assertNoChange(patient, NO_NAME, NOTHING);
        assertThat(applyWithBirthDate(patient, NO_NAME, NOTHING)).isEmpty();

        assertThat(patient.getName()).extracting(HumanName::getFamily).containsExactly("Maiden");
    }

    /** As CareBridge wrote them before it had placeholders. */
    @Test
    void addsNothingToAPatientThatTheMessageDoesNotChange() {
        var patient = new Patient();
        apply(patient, NO_NAME, NOTHING);
        patient.setName(null).setGender(null);

        assertNoChange(patient, NO_NAME, NOTHING);
        assertThat(applyWithBirthDate(patient, NO_NAME, NOTHING))
                .containsExactly("MISSING_VALUE PID-5", "MISSING_VALUE PID-8");
        assertUnknown(patient);
    }

    /** Another system may know why there is no name. */
    @Test
    void keepsTheReasonOfAnotherSystemForAMissingName() {
        var patient = new Patient();
        HumanName masked = new HumanName();
        masked.addExtension(EXTENSION, new CodeType("masked"));
        patient.addName(masked);

        assertThat(apply(patient, NO_NAME, new Present<>("F"))).isEmpty();
        assertThat(patient.getName()).singleElement().matches(masked::equalsDeep);

        apply(patient, ADA, NOTHING);
        assertKnown(patient);
    }

    @Test
    void marksTheTypeOfAVisitAsUnknownUntilThereIsOne() {
        var visit = new Encounter();

        assertThat(apply(visit, NOTHING)).isEmpty();
        assertType(visit, REASONS, "unknown");
        assertNoChange(visit, NOTHING);
        assertNoChange(visit, REMOVED);

        apply(visit, new Present<>("E"));
        assertType(visit, "http://terminology.hl7.org/CodeSystem/v2-0007", "E");
        assertNoChange(visit, NOTHING);
        // Not a code that we know, so the known one stays.
        assertNoChange(visit, new Present<>("X"));

        assertThat(apply(visit, REMOVED)).isEmpty();
        assertType(visit, REASONS, "unknown");
    }

    /** A late message, of which only the end or nothing at all is still up to date. */
    @Test
    void neverChangesAKnownTypeWithAPartOfAMessage() {
        var visit = new Encounter();
        apply(visit, new Present<>("E"));

        for (FieldValue<String> type : List.of(NOTHING, REMOVED)) {
            Encounter ended = visit.copy();
            discharge(type).visit().applyTo(ended, PATIENT, Set.of(AdmissionPart.END));
            assertThat(ended.getStatus()).isEqualTo(Encounter.EncounterStatus.FINISHED);
            assertType(ended, "http://terminology.hl7.org/CodeSystem/v2-0007", "E");

            Encounter untouched = visit.copy();
            discharge(type).visit().applyTo(untouched, PATIENT, EnumSet.noneOf(AdmissionPart.class));
            assertThat(untouched.equalsDeep(visit)).isTrue();
        }
    }

    /** A visit from before there were placeholders. */
    @Test
    void addsATypeOnlyToAVisitThatTheMessageChanges() {
        var visit = new Encounter();
        apply(visit, NOTHING);
        visit.setType(null);

        assertNoChange(visit, NOTHING);
        discharge(NOTHING).visit().applyTo(visit, PATIENT, EnumSet.noneOf(AdmissionPart.class));
        assertThat(visit.hasType()).isFalse();

        discharge(NOTHING).visit().applyTo(visit, PATIENT, Set.of(AdmissionPart.END));
        assertType(visit, REASONS, "unknown");
        assertFollowsUsCore(visit);
    }

    /** The server does not check what others write. */
    @Test
    void copesWithATypeThatLacksItsCode() {
        for (Coding coding : List.of(new Coding(), new Coding().setSystem(REASONS), new Coding().setCode("unknown"),
                new Coding().setDisplay("Check-up"))) {
            var visit = new Encounter();
            apply(visit, NOTHING);
            visit.setType(null).addType().addCoding(coding)
                    .addExtension("http://example.org/ours", new StringType("x"));
            Encounter before = visit.copy();

            discharge(NOTHING).visit().applyTo(visit, PATIENT, Set.of(AdmissionPart.END));

            assertThat(visit.getType()).singleElement().matches(before.getTypeFirstRep()::equalsDeep);
        }
    }

    @ParameterizedTest
    @CsvSource({
            "I, '',       temp-unknown",
            "I, '\"\"',   temp-unknown",
            "X, '',       unknown",
            "F, |||A,     unknown",
            "P, |||A,     unknown",
            "C, |||A,     unknown",
            "F, '\"\"|||A', unknown"})
    void saysWhyAResultHasNoValue(String status, String content, String reason) {
        Observation result = new Observation();
        apply(result, status, content);

        assertReason(result, reason);
        assertNoChange(result, status, content);
    }

    /** FHIR allows a reason only without a value. If one stayed, every result that was pending would be refused. */
    @ParameterizedTest
    @CsvSource({"I, P", "I, F", "I, C", "X, F", "X, P"})
    void dropsTheReasonWhenThereIsAValue(String before, String after) {
        Observation result = new Observation();
        apply(result, before, "");

        apply(result, after, "5.10|||N");

        assertThat(result.hasValue()).isTrue();
        assertThat(result.hasDataAbsentReason()).isFalse();
    }

    @Test
    void changesTheReasonTogetherWithTheStatus() {
        Observation result = new Observation();
        apply(result, "I", "");
        apply(result, "X", "");
        assertReason(result, "unknown");
        apply(result, "I", "");
        assertReason(result, "temp-unknown");
        apply(result, "F", "|||A");
        assertReason(result, "unknown");
    }

    @Test
    void givesAReasonWhenAValueIsTakenAway() {
        Observation cancelled = new Observation();
        apply(cancelled, "P", "5.10|||N");
        apply(cancelled, "X", "");
        assertReason(cancelled, "unknown");

        Observation corrected = new Observation();
        apply(corrected, "F", "5.10|||N");
        apply(corrected, "C", "\"\"|||A");
        assertReason(corrected, "unknown");
        apply(corrected, "C", "4.30|||N");
        assertThat(corrected.hasDataAbsentReason()).isFalse();
    }

    /** What it said is evidence, a value as well as a reason. */
    @ParameterizedTest
    @ValueSource(strings = {"D", "W"})
    void keepsWhatAWithdrawnResultSaid(String status) {
        Observation known = new Observation();
        apply(known, "F", "5.10|||N");
        for (String content : List.of("", "\"\"", "4.30")) {
            apply(known, status, content);
            assertThat(known.getValueQuantity().getValue()).isEqualTo("5.10");
            assertThat(known.hasDataAbsentReason()).isFalse();
        }
        apply(known, "F", "4.30|||N");
        assertThat(known.getStatus()).isEqualTo(ObservationStatus.CORRECTED);
        assertThat(known.hasDataAbsentReason()).isFalse();

        Observation pending = new Observation();
        apply(pending, "I", "");
        apply(pending, status, "");
        assertReason(pending, "temp-unknown");

        // From before there were reasons.
        pending.setStatus(ObservationStatus.REGISTERED).setDataAbsentReason(null);
        apply(pending, status, "");
        assertReason(pending, "unknown");
        assertNoChange(pending, status, "");
    }

    @Test
    void addsNoReasonToAResultThatTheMessageDoesNotChange() {
        for (List<String> message : List.of(List.of("I", ""), List.of("X", ""), List.of("F", "|||A"))) {
            Observation result = new Observation();
            apply(result, message.get(0), message.get(1));
            result.setDataAbsentReason(null);

            assertNoChange(result, message.get(0), message.get(1));
        }
    }

    @Test
    void keepsTheReasonOfAnotherSystemUntilThereIsAnOutcome() {
        Observation result = new Observation();
        apply(result, "I", "");
        CodeableConcept declined = new CodeableConcept(new Coding(REASONS, "asked-declined", null));
        result.setDataAbsentReason(declined.copy());

        assertNoChange(result, "I", "");
        apply(result, "X", "");
        assertReason(result, "asked-declined");

        apply(result, "F", "|||A");
        assertReason(result, "unknown");
        result.setDataAbsentReason(declined.copy());
        assertNoChange(result, "F", "|||A");
    }

    @Test
    void copesWithAReasonThatLacksItsCode() {
        for (CodeableConcept reason : List.of(new CodeableConcept(new Coding().setDisplay("Lost")),
                new CodeableConcept().setText("Lost"), new CodeableConcept(new Coding().setSystem(REASONS)))) {
            Observation result = new Observation();
            apply(result, "I", "");
            result.setDataAbsentReason(reason.copy());

            change("X", "").applyTo(result, ObservationStatus.CANCELLED, PATIENT, null);

            assertThat(result.getDataAbsentReason().equalsDeep(reason)).isTrue();
        }
    }

    /** US Core allows that the parts have the values. */
    @Test
    void addsNoReasonToAResultWithParts() {
        Observation result = new Observation();
        result.addComponent().setCode(new CodeableConcept().setText("Part")).setValue(new StringType("clear"));

        apply(result, "I", "");

        assertThat(result.hasDataAbsentReason()).isFalse();
    }

    private static List<String> apply(Patient patient, FieldValue<PersonName> name, FieldValue<String> sex) {
        return apply(patient, message(MessageType.PATIENT_UPDATE, name, NOTHING, sex, NOTHING, NOTHING));
    }

    /** Something else changes too. */
    private static List<String> applyWithBirthDate(
            Patient patient, FieldValue<PersonName> name, FieldValue<String> sex) {
        patient.setBirthDate(null);
        return apply(patient, message(
                MessageType.PATIENT_UPDATE, name, new Present<>("19700517"), sex, NOTHING, NOTHING));
    }

    /** Returns every warning, those about the message included. */
    private static List<String> apply(Patient patient, MappedAdmission message) {
        List<MessageIssue> found = message.changes().applyTo(patient);
        assertFollowsUsCore(patient);
        return Stream.concat(message.issues().stream(), found.stream())
                .peek(issue -> assertThat(issue.isError()).isFalse())
                .map(issue -> issue.code() + " " + issue.location()).toList();
    }

    private static void assertNoChange(Patient patient, FieldValue<PersonName> name, FieldValue<String> sex) {
        Patient after = patient.copy();
        assertThat(message(MessageType.PATIENT_UPDATE, name, NOTHING, sex, NOTHING, NOTHING).changes().applyTo(after))
                .isEmpty();
        assertThat(after.equalsDeep(patient)).isTrue();
    }

    private static void assertUnknown(Patient patient) {
        assertThat(patient.getName()).singleElement().satisfies(name -> {
            assertThat(name.getNameAsSingleString()).isNullOrEmpty();
            assertThat(name.getExtensionByUrl(EXTENSION).getValue().primitiveValue()).isEqualTo("unknown");
        });
        assertThat(patient.getGender()).isEqualTo(AdministrativeGender.UNKNOWN);
    }

    private static void assertKnown(Patient patient) {
        assertThat(patient.getName()).singleElement().satisfies(name -> {
            assertThat(name.getFamily()).isEqualTo("Example");
            assertThat(name.hasExtension()).isFalse();
        });
        assertThat(patient.getGender()).isEqualTo(AdministrativeGender.FEMALE);
    }

    private static List<MessageIssue> apply(Encounter visit, FieldValue<String> type) {
        List<MessageIssue> issues = admission(type).visit().applyTo(visit, PATIENT);
        assertFollowsUsCore(visit);
        return issues;
    }

    private static void assertNoChange(Encounter visit, FieldValue<String> type) {
        Encounter after = visit.copy();
        assertThat(admission(type).visit().applyTo(after, PATIENT)).isEmpty();
        assertThat(after.equalsDeep(visit)).isTrue();
    }

    private static void assertType(Encounter visit, String system, String code) {
        assertThat(visit.getType()).singleElement().satisfies(type ->
                assertThat(type.getCoding()).singleElement().extracting(Coding::getSystem, Coding::getCode)
                        .containsExactly(system, code));
    }

    /** Applies the message as the writer does. It must not be refused. */
    private static void apply(Observation result, String status, String content) {
        ObservationChanges change = change(status, content);
        ResultRules.Decision decision = ResultRules.decide(change, result.hasStatus() ? result : null);
        assertThat(decision.isRefused()).as("%s %s", status, content).isFalse();
        change.applyTo(result, decision.status(), PATIENT, null);
        assertFollowsUsCore(result);
    }

    private static void assertNoChange(Observation result, String status, String content) {
        Observation after = result.copy();
        ObservationChanges change = change(status, content);
        change.applyTo(after, ResultRules.decide(change, result).status(), PATIENT, null);
        assertThat(after.equalsDeep(result)).isTrue();
    }

    private static void assertReason(Observation result, String code) {
        assertThat(result.hasValue()).isFalse();
        assertThat(result.getDataAbsentReason().getCoding()).singleElement()
                .extracting(Coding::getSystem, Coding::getCode).containsExactly(REASONS, code);
    }

    private static void assertFollowsUsCore(Resource resource) {
        for (ResourceValidator validator : VALIDATORS) {
            assertThat(validator.validate(resource.copy())).isEmpty();
        }
    }

    /** @param content OBX-5 to OBX-8, or as many of them as matter */
    private static ObservationChanges change(String status, String content) {
        long separators = content.chars().filter(character -> character == '|').count();
        return LabResultsMapper.map(LabMessages.readOrder(
                "OBR|1||L1^LAB1|24326-1^Electrolytes^LN|||202612190905|||||||||||||||20261219104000||CH|F",
                "OBX|1|NM|2823-3^Potassium^LN||" + content + "|".repeat(3 - (int) separators) + "|||" + status),
                unit -> true).changes().reports().getFirst().observations().getFirst();
    }

    private static AdmissionChanges admission(FieldValue<String> type) {
        return message(MessageType.ADMISSION, ADA, NOTHING, NOTHING, type, NOTHING).changes();
    }

    private static AdmissionChanges discharge(FieldValue<String> type) {
        return message(MessageType.DISCHARGE, ADA, NOTHING, NOTHING, type, new Present<>("202612191640")).changes();
    }

    private static MappedAdmission message(MessageType event, FieldValue<PersonName> name,
            FieldValue<String> birthDate, FieldValue<String> sex, FieldValue<String> type, FieldValue<String> end) {
        return AdmissionMapper.map(new Admission(event, new Present<>("20261219083000"),
                new AssignedIdentifier("https://a.example/mrn", "1"), name, birthDate, sex,
                ContactDetails.NOT_MENTIONED, new AssignedIdentifier("https://a.example/visit", "1"), "I", type,
                new Present<>("202612190815"), end, new Absent<>(), ZoneId.of("America/New_York")),
                Instant.parse("2026-12-19T13:31:00Z"));
    }
}
