package io.github.mirotol.carebridge.mapping;

import static org.assertj.core.api.Assertions.assertThat;

import org.hl7.fhir.r4.model.Enumerations.AdministrativeGender;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class GenderCodesTest {

    @ParameterizedTest
    @CsvSource({
            "F, FEMALE",
            "M, MALE",
            "O, OTHER",
            "U, UNKNOWN",
            "A, OTHER",
            "N, OTHER"})
    void followsTheOfficialMap(String code, AdministrativeGender expected) {
        assertThat(GenderCodes.toGender(code)).contains(expected);
    }

    /** "Unknown" is a statement by the sender. A code that we do not understand is not that statement. */
    @ParameterizedTest
    @ValueSource(strings = {"X", "f", "Female", ""})
    void doesNotGuess(String code) {
        assertThat(GenderCodes.toGender(code)).isEmpty();
    }
}
