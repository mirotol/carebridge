package io.github.mirotol.carebridge.hl7;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Duration;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ConfiguredSourceTest {

    @Test
    void takesTheSilenceLimitsFromTheSettings() {
        assertThat(new MessageParser(LabMessages.settings()).sources()).containsExactlyInAnyOrder(
                new ConfiguredSource("hospital-a", Duration.ofHours(4)),
                new ConfiguredSource("hospital-a-lab", Duration.ofHours(12)));
    }

    /** Otherwise the source would always be silent, and everybody would learn to ignore it. */
    @ParameterizedTest
    @ValueSource(strings = {"PT0S", "PT-4H"})
    void refusesALimitThatHasAlwaysPassed(Duration limit) {
        assertThatIllegalArgumentException().isThrownBy(() -> new Hl7Properties.Source("ADT1", "HOSP_A",
                        ZoneOffset.UTC, limit, null, null, null, null, null))
                .withMessageContaining("silence-limit");
    }
}
