package io.github.mirotol.carebridge.mapping;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.mirotol.carebridge.hl7.FieldValue;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageIssue.Code;
import io.github.mirotol.carebridge.messaging.TimeRange;

class RecordedTimesTest {

    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    /** 08:30 in New York. */
    private static final Instant RECEIVED = Instant.parse("2026-12-19T13:30:00Z");

    private final List<MessageIssue> issues = new ArrayList<>();

    @ParameterizedTest
    @ValueSource(strings = {
            "20261219082959", "202612190830", "20261218", "2020",
            "20261219",          // the day is not over, but it has begun
            "20261219083500",    // as far ahead as we tolerate
            "20261219143000+0100"})
    void trustsATimeThatIsNotLaterThanTheArrival(String text) {
        assertThat(read(new FieldValue.Present<>(text))).isNotNull();
        assertThat(issues).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"20261219083501", "202612190836", "20261220", "2027", "20261219083000-0600"})
    void doesNotTrustATimeInTheFuture(String text) {
        assertThat(read(new FieldValue.Present<>(text))).isNull();
        assertWarning(Code.INVALID_VALUE, "later than the arrival");
    }

    @ParameterizedTest
    @ValueSource(strings = {"soon", "20260230", "202603080230"})
    void doesNotTrustATimeThatDoesNotExist(String text) {
        assertThat(read(new FieldValue.Present<>(text))).isNull();
        assertWarning(Code.INVALID_VALUE, "not a valid HL7 time");
    }

    @Test
    void warnsIfThereIsNoTime() {
        assertThat(read(new FieldValue.Absent<>())).isNull();
        assertWarning(Code.MISSING_VALUE, "missing");

        issues.clear();
        assertThat(read(new FieldValue.Deleted<>())).isNull();
        assertWarning(Code.MISSING_VALUE, "missing");
    }

    private TimeRange read(FieldValue<String> field) {
        return RecordedTimes.toRange(field, NEW_YORK, RECEIVED, issues);
    }

    /** A warning and not an error: the message is still used. */
    private void assertWarning(Code code, String description) {
        assertThat(issues).singleElement().satisfies(issue -> {
            assertThat(issue.isError()).isFalse();
            assertThat(issue.code()).isEqualTo(code);
            assertThat(issue.location()).isEqualTo("EVN-2");
            assertThat(issue.description()).contains(description).contains("the order of arrival decides");
        });
    }
}
