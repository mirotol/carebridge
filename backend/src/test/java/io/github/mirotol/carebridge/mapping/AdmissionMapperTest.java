package io.github.mirotol.carebridge.mapping;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.ZoneId;

import org.hl7.fhir.r4.model.ContactPoint;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Enumerations.AdministrativeGender;
import org.hl7.fhir.r4.model.HumanName;
import org.hl7.fhir.r4.model.HumanName.NameUse;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import io.github.mirotol.carebridge.hl7.Admission;
import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.hl7.ContactDetails;
import io.github.mirotol.carebridge.hl7.FieldValue;
import io.github.mirotol.carebridge.hl7.FieldValue.Absent;
import io.github.mirotol.carebridge.hl7.FieldValue.Deleted;
import io.github.mirotol.carebridge.hl7.FieldValue.Present;
import io.github.mirotol.carebridge.hl7.PersonName;
import io.github.mirotol.carebridge.hl7.RaceAndEthnicity;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageType;
import io.github.mirotol.carebridge.messaging.TimeRange;

class AdmissionMapperTest {

    private static final AssignedIdentifier MRN = new AssignedIdentifier("https://a.example/mrn", "12345");
    private static final AssignedIdentifier VISIT = new AssignedIdentifier("https://a.example/visit", "V9001");
    private static final FieldValue<String> RECORDED = text("20261219083000");
    private static final FieldValue<PersonName> ADA =
            new Present<>(new PersonName("Example", "Ada", "M", "Jr", "Dr"));

    @Test
    void mapsANewPatient() {
        Patient patient = patientAfter(admission(ADA, text("19700517"), text("F")), new Patient());

        assertThat(patient.getIdentifierFirstRep().getSystem()).isEqualTo(MRN.system());
        assertThat(patient.getIdentifierFirstRep().getValue()).isEqualTo(MRN.value());
        assertThat(patient.getIdentifierFirstRep().getType().getCodingFirstRep().getCode()).isEqualTo("MR");
        assertThat(patient.getNameFirstRep().getNameAsSingleString()).isEqualTo("Dr Ada M Example Jr");
        assertThat(patient.getNameFirstRep().getUse()).isEqualTo(NameUse.OFFICIAL);
        assertThat(patient.getBirthDateElement().getValueAsString()).isEqualTo("1970-05-17");
        assertThat(patient.getGender()).isEqualTo(AdministrativeGender.FEMALE);
    }

    @Test
    void mapsANewEncounter() {
        Encounter encounter = new Encounter();
        map(visit("I", text("E"), text("202612190815"))).changes().visit()
                .applyTo(encounter, new Reference("Patient/1"));

        assertThat(encounter.getIdentifierFirstRep().getSystem()).isEqualTo(VISIT.system());
        assertThat(encounter.getIdentifierFirstRep().getValue()).isEqualTo(VISIT.value());
        assertThat(encounter.getSubject().getReference()).isEqualTo("Patient/1");
        assertThat(encounter.getClass_().getCode()).isEqualTo("IMP");
        assertThat(encounter.getStatus()).isEqualTo(Encounter.EncounterStatus.INPROGRESS);
        assertThat(encounter.getTypeFirstRep().getCodingFirstRep().getCode()).isEqualTo("E");
        assertThat(encounter.getPeriod().getStartElement().getValueAsString()).isEqualTo("2026-12-19T08:15:00-05:00");
    }

    @Test
    void keepsWhatTheMessageDoesNotMention() {
        Patient patient = patientAfter(admission(new Absent<>(), new Absent<>(), new Absent<>()), existingPatient());

        assertThat(patient.equalsDeep(existingPatient())).isTrue();
    }

    @Test
    void clearsOnlyWhatTheMessageDeletes() {
        Patient patient = patientAfter(admission(new Deleted<>(), new Deleted<>(), new Deleted<>()), existingPatient());

        assertThat(patient.hasBirthDate()).isFalse();
        assertThat(patient.getGender()).isEqualTo(AdministrativeGender.UNKNOWN);
        assertThat(patient.getName()).singleElement().extracting(HumanName::getUse).isEqualTo(NameUse.MAIDEN);
        assertThat(patient.getIdentifier()).hasSize(1);
        assertThat(patient.getTelecomFirstRep().getValue()).isEqualTo("555-0100");
    }

    @Test
    void replacesTheOfficialNameAndKeepsOthers() {
        Patient patient = patientAfter(admission(ADA, new Absent<>(), new Absent<>()), existingPatient());

        assertThat(patient.getName()).extracting(HumanName::getFamily).containsExactlyInAnyOrder("Example", "Maiden");
    }

    @ParameterizedTest
    @CsvSource({
            "19600101, false",
            "1960,     false",
            "196001,   false",
            "19600102, true",
            "1961,     true"})
    void noticesABirthDateThatCannotBeTheSame(String sent, boolean contradicts) {
        var changes = map(admission(new Absent<>(), text(sent), new Absent<>())).changes();

        assertThat(changes.contradictsBirthDateOf(existingPatient())).isEqualTo(contradicts);
        assertThat(changes.contradictsBirthDateOf(new Patient())).isFalse();
    }

    @Test
    void keepsTheMorePreciseBirthDate() {
        Patient patient = patientAfter(admission(new Absent<>(), text("1960"), new Absent<>()), existingPatient());

        assertThat(patient.getBirthDateElement().getValueAsString()).isEqualTo("1960-01-01");
    }

    @Test
    void rejectsAnUnknownPatientClass() {
        MappedAdmission mapped = map(visit("X", new Absent<>(), new Absent<>()));

        assertThat(mapped.changes()).isNull();
        assertThat(mapped.issues()).singleElement().satisfies(issue -> {
            assertThat(issue.isError()).isTrue();
            assertThat(issue.location()).isEqualTo("PV1-2");
        });
    }

    @Test
    void warnsAboutUnknownOptionalCodesAndKeepsTheOldValue() {
        MappedAdmission mapped = map(admission(new Absent<>(), new Absent<>(), text("X")));
        Patient patient = existingPatient();
        mapped.changes().applyTo(patient);

        assertThat(patient.getGender()).isEqualTo(AdministrativeGender.MALE);
        assertThat(mapped.issues()).singleElement().satisfies(issue -> {
            assertThat(issue.isError()).isFalse();
            assertThat(issue.location()).isEqualTo("PID-8");
        });
    }

    @Test
    void rejectsDatesThatDoNotExist() {
        assertThat(map(admission(new Absent<>(), text("19700230"), new Absent<>())).issues())
                .singleElement().extracting(MessageIssue::location).isEqualTo("PID-7");
        assertThat(map(visit("I", new Absent<>(), text("202603080230"))).issues())
                .singleElement().extracting(MessageIssue::location).isEqualTo("PV1-44");
    }

    @Test
    void warnsWhenAnAdmissionTimeHappenedTwice() {
        MappedAdmission mapped = map(visit("I", new Absent<>(), text("202611010130")));

        assertThat(mapped.changes()).isNotNull();
        assertThat(mapped.issues()).singleElement().satisfies(issue -> {
            assertThat(issue.isError()).isFalse();
            assertThat(issue.code()).isEqualTo(MessageIssue.Code.AMBIGUOUS_TIME);
        });
    }

    @Test
    void saysWhenTheAdmissionWasRecorded() {
        MappedAdmission mapped = map(visit("I", new Absent<>(), new Absent<>()));

        assertThat(mapped.issues()).isEmpty();
        assertThat(mapped.recordedAt()).isEqualTo(
                new TimeRange(Instant.parse("2026-12-19T13:30:00Z"), Instant.parse("2026-12-19T13:30:01Z")));
    }

    private static Patient existingPatient() {
        Patient patient = new Patient();
        patient.addIdentifier().setSystem(MRN.system()).setValue(MRN.value());
        patient.addName().setUse(NameUse.OFFICIAL).setFamily("Old");
        patient.addName().setUse(NameUse.MAIDEN).setFamily("Maiden");
        patient.setGender(AdministrativeGender.MALE);
        patient.getBirthDateElement().setValueAsString("1960-01-01");
        patient.addTelecom().setSystem(ContactPoint.ContactPointSystem.PHONE).setValue("555-0100");
        return patient;
    }

    private static Patient patientAfter(Admission admission, Patient patient) {
        map(admission).changes().applyTo(patient);
        return patient;
    }

    private static MappedAdmission map(Admission admission) {
        return AdmissionMapper.map(admission, Instant.parse("2026-12-19T13:31:00Z"));
    }

    private static Admission admission(
            FieldValue<PersonName> name, FieldValue<String> birthDate, FieldValue<String> sex) {
        return new Admission(MessageType.ADMISSION, RECORDED, MRN, name, birthDate, sex,
                ContactDetails.NOT_MENTIONED, RaceAndEthnicity.NOT_MENTIONED, VISIT, "I",
                new Absent<>(), new Absent<>(), new Absent<>(), new Absent<>(), ZoneId.of("America/New_York"));
    }

    private static Admission visit(String patientClass, FieldValue<String> type, FieldValue<String> admittedAt) {
        return new Admission(MessageType.ADMISSION, RECORDED, MRN, new Absent<>(), new Absent<>(), new Absent<>(),
                ContactDetails.NOT_MENTIONED, RaceAndEthnicity.NOT_MENTIONED,
                VISIT, patientClass, type, admittedAt, new Absent<>(), new Absent<>(), ZoneId.of("America/New_York"));
    }

    private static FieldValue<String> text(String value) {
        return new Present<>(value);
    }
}
