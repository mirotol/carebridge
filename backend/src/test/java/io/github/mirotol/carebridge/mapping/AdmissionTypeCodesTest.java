package io.github.mirotol.carebridge.mapping;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AdmissionTypeCodesTest {

    @ParameterizedTest
    @ValueSource(strings = {"A", "C", "E", "L", "N", "R", "U"})
    void keepsTheV2CodeAndItsSystem(String code) {
        assertThat(AdmissionTypeCodes.toCoding(code)).hasValueSatisfying(coding -> {
            assertThat(coding.getSystem()).isEqualTo("http://terminology.hl7.org/CodeSystem/v2-0007");
            assertThat(coding.getCode()).isEqualTo(code);
            assertThat(coding.getDisplay()).isNotBlank();
        });
    }

    @Test
    void doesNotGuess() {
        assertThat(AdmissionTypeCodes.toCoding("X")).isEmpty();
    }
}
