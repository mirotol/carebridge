package io.github.mirotol.carebridge.mapping;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.ZoneId;

import org.hl7.fhir.r4.model.DateType;
import org.hl7.fhir.r4.model.Patient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.hl7.FieldValue;
import io.github.mirotol.carebridge.hl7.PatientMerge;
import io.github.mirotol.carebridge.messaging.MessageIssue;

class PatientMergeMapperTest {

    private static final Instant RECEIVED = Instant.parse("2026-12-21T16:00:05Z");

    @Test
    void translatesTheBirthDateAndTheRecordedTime() {
        MappedPatientMerge mapped = map("20261221110000", "19700517");

        assertThat(mapped.issues()).isEmpty();
        assertThat(mapped.changes().birthDate()).isEqualTo(new FieldValue.Present<>("1970-05-17"));
        assertThat(mapped.recordedAt().start()).isEqualTo("2026-12-21T16:00:00Z");
    }

    @Test
    void refusesABirthDateThatIsNone() {
        MappedPatientMerge mapped = map("20261221110000", "19700230");

        assertThat(mapped.changes()).isNull();
        assertThat(mapped.issues()).singleElement().extracting(MessageIssue::location).isEqualTo("PID-7");
    }

    @Test
    void doesWithoutTheRecordedTime() {
        MappedPatientMerge mapped = map("", "19700517");

        assertThat(mapped.changes()).isNotNull();
        assertThat(mapped.recordedAt()).isNull();
        assertThat(mapped.issues()).singleElement().extracting(MessageIssue::isError).isEqualTo(false);
    }

    @ParameterizedTest
    @CsvSource({
            "1970-05-17, 1970-05-17, false",
            "1970-05-17, 1970-07-15, true",
            "1970, 1970-05-17, false",
            "1970-05-17, 1970-05, false",
            "1970-06, 1970-05-17, true",
            ", 1970-05-17, false",
            "1970-05-17, , false",
            ", , false"})
    void comparesTheBirthDatesOfTwoPatients(String one, String other, boolean areOther) {
        assertThat(PatientMergeChanges.haveOtherBirthDates(born(one), born(other))).isEqualTo(areOther);
    }

    private static Patient born(String date) {
        return new Patient().setBirthDateElement(date == null ? null : new DateType(date));
    }

    private static MappedPatientMerge map(String recordedAt, String birthDate) {
        return PatientMergeMapper.map(new PatientMerge(
                FieldValue.of(recordedAt), new AssignedIdentifier("https://a.example/mrn", "1"),
                new AssignedIdentifier("https://a.example/mrn", "2"), FieldValue.of(birthDate),
                ZoneId.of("America/New_York")), RECEIVED);
    }
}
