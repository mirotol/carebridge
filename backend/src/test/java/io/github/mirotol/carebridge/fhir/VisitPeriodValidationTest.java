package io.github.mirotol.carebridge.fhir;

import static io.github.mirotol.carebridge.fhir.TestValidators.VALIDATOR;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Reference;
import org.junit.jupiter.api.Test;

import io.github.mirotol.carebridge.hl7.Admission;
import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.hl7.ContactDetails;
import io.github.mirotol.carebridge.hl7.FieldValue.Absent;
import io.github.mirotol.carebridge.hl7.FieldValue.Present;
import io.github.mirotol.carebridge.hl7.RaceAndEthnicity;
import io.github.mirotol.carebridge.mapping.AdmissionMapper;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageType;

/**
 * The mapping and the validator compare the two times of a visit separately. If they disagreed, a discharge would
 * fail although nothing is wrong with it.
 */
class VisitPeriodValidationTest {

    /** Around midnight in New York and in UTC, and as precise or vague as HL7 v2 allows. */
    private static final List<String> TIMES = List.of(
            "2026", "202612", "20261218", "20261219", "20261220", "2026121908", "202612190815", "20261219081500",
            "20261219081500.5", "202612182330", "202612190030", "202612191859", "202612191901", "202612192330",
            "202612192330-0500", "202612200030+0200", "202612200030", "202701", "2027");

    @Test
    void neverMakesAPeriodThatTheValidatorRefuses() {
        int kept = 0;
        for (String start : TIMES) {
            for (String end : TIMES) {
                var encounter = new Encounter();
                List<MessageIssue> issues = AdmissionMapper.map(discharge(start, end), Instant.now()).changes().visit()
                        .applyTo(encounter, new Reference("Patient/1"));
                if (issues.stream().noneMatch(MessageIssue::isError)) {
                    assertThatCode(() -> VALIDATOR.validate(encounter)).as("%s to %s", start, end)
                            .doesNotThrowAnyException();
                    kept += encounter.getPeriod().hasEnd() ? 1 : 0;
                }
            }
        }
        assertThat(kept).isGreaterThan(TIMES.size());
    }

    private static Admission discharge(String start, String end) {
        return new Admission(MessageType.DISCHARGE, new Present<>("20261219083000"),
                new AssignedIdentifier("https://a.example/mrn", "1"), new Absent<>(), new Absent<>(), new Absent<>(),
                ContactDetails.NOT_MENTIONED, RaceAndEthnicity.NOT_MENTIONED,
                new AssignedIdentifier("https://a.example/visit", "1"), "I", new Absent<>(),
                new Present<>(start), new Present<>(end), new Absent<>(), ZoneId.of("America/New_York"));
    }
}
