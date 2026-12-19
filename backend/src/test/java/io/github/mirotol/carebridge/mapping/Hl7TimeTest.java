package io.github.mirotol.carebridge.mapping;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.time.ZoneId;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.mirotol.carebridge.mapping.Hl7Time.Converted;
import io.github.mirotol.carebridge.mapping.Hl7Time.InvalidTimeException;
import io.github.mirotol.carebridge.mapping.Hl7Time.Note;

class Hl7TimeTest {

    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

    @ParameterizedTest
    @CsvSource({
            "2026,                     2026",
            "202612,                   2026-12",
            "20261219,                 2026-12-19",
            "202612190815,             2026-12-19T08:15:00-05:00",
            "202607190815,             2026-07-19T08:15:00-04:00",
            "20261219081530,           2026-12-19T08:15:30-05:00",
            "20261219081530.25,        2026-12-19T08:15:30.25-05:00"})
    void keepsThePrecisionAndUsesTheZoneOfTheSource(String hl7, String fhir) throws Exception {
        assertThat(Hl7Time.toDateTime(hl7, NEW_YORK)).isEqualTo(new Converted(fhir, Note.NONE));
    }

    @ParameterizedTest
    @CsvSource({
            "202612190815+0200, 2026-12-19T08:15:00+02:00",
            "202612190815+0000, 2026-12-19T08:15:00Z",
            "202611010130-0500, 2026-11-01T01:30:00-05:00"})
    void prefersAnOffsetInTheMessage(String hl7, String fhir) throws Exception {
        assertThat(Hl7Time.toDateTime(hl7, NEW_YORK)).isEqualTo(new Converted(fhir, Note.NONE));
    }

    @Test
    void usesTheFirstOfTwoIdenticalLocalTimes() throws Exception {
        assertThat(Hl7Time.toDateTime("202611010130", NEW_YORK))
                .isEqualTo(new Converted("2026-11-01T01:30:00-04:00", Note.HAPPENED_TWICE));
    }

    @Test
    void doesNotInventMinutes() throws Exception {
        assertThat(Hl7Time.toDateTime("2026121908", NEW_YORK))
                .isEqualTo(new Converted("2026-12-19", Note.HOUR_DROPPED));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "202603080230",       // skipped when the clocks went forward
            "20260230", "20261301", "202612192400", "202612190860", "202612190815+9900",
            "0000", "26", "2026-12-19", "20261219 0815", "19/12/2026", "soon", ""})
    void refusesTimesThatDoNotExist(String hl7) {
        assertThatExceptionOfType(InvalidTimeException.class)
                .isThrownBy(() -> Hl7Time.toDateTime(hl7, NEW_YORK));
    }

    @ParameterizedTest
    @CsvSource({
            "1970,                1970",
            "197005,              1970-05",
            "19700517,            1970-05-17",
            "19700517233000+0900, 1970-05-17"})
    void neverMovesABirthDate(String hl7, String fhir) throws Exception {
        assertThat(Hl7Time.toDate(hl7)).isEqualTo(fhir);
    }
}
