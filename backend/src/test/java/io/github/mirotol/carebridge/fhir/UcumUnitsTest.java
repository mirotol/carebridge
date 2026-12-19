package io.github.mirotol.carebridge.fhir;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class UcumUnitsTest {

    private static final UcumUnits UNITS = new UcumUnits();

    @ParameterizedTest
    @ValueSource(strings = {"mmol/L", "mg/dL", "%", "10*9/L", "10^9/L", "m[IU]/mL", "mL/min/{1.73_m2}", "1"})
    void recognizesUcum(String unit) {
        assertThat(UNITS.isValid(unit)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"MMOL/L", "mg / dL", "IU/mL", "cells", "mg/"})
    void refusesAnythingElse(String unit) {
        assertThat(UNITS.isValid(unit)).isFalse();
    }
}
