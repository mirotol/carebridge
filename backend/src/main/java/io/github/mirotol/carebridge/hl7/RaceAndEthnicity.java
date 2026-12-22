package io.github.mirotol.carebridge.hl7;

import java.util.List;

/**
 * The race and ethnicity of a patient, as sent. They are kept, but never shown and never used to decide anything
 * (ADR 30).
 *
 * @param races       PID-10
 * @param ethnicities PID-22
 */
public record RaceAndEthnicity(
        FieldValue<List<RaceOrEthnicity>> races,
        FieldValue<List<RaceOrEthnicity>> ethnicities) {

    /** For a message that has neither of the two fields. */
    public static final RaceAndEthnicity NOT_MENTIONED =
            new RaceAndEthnicity(new FieldValue.Absent<>(), new FieldValue.Absent<>());
}
