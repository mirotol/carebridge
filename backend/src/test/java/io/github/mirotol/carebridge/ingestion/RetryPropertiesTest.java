package io.github.mirotol.carebridge.ingestion;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class RetryPropertiesTest {

    private final RetryProperties retry = new RetryProperties(
            Duration.ofSeconds(1), Duration.ofMinutes(5), Duration.ofSeconds(10), Duration.ofMinutes(15), 100);

    @ParameterizedTest
    @CsvSource({"1, 10", "2, 20", "3, 40", "7, 640", "8, 900", "9, 900", "100, 900"})
    void doublesTheWaitUpToALimit(int attempt, int expectedSeconds) {
        assertThat(retry.waitAfter(attempt)).hasSeconds(expectedSeconds);
    }
}
