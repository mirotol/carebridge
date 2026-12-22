package io.github.mirotol.carebridge.mapping;

import java.util.List;

import org.hl7.fhir.r4.model.Extension;
import org.hl7.fhir.r4.model.Patient;

import io.github.mirotol.carebridge.hl7.FieldValue;

/**
 * What a message changes about the race and ethnicity of a patient, in FHIR terms (ADR 30). A patient can have each of
 * the two extensions only once, so a message speaks about the whole of it, like about the gender, whoever wrote it.
 */
record RaceAndEthnicityChanges(FieldValue<Extension> race, FieldValue<Extension> ethnicity) {

    /** @see <a href="https://hl7.org/fhir/us/core/STU6.1/StructureDefinition-us-core-race.html">US Core race</a> */
    static final String RACE = "http://hl7.org/fhir/us/core/StructureDefinition/us-core-race";

    /** @see <a href="https://hl7.org/fhir/us/core/STU6.1/StructureDefinition-us-core-ethnicity.html">US Core ethnicity</a> */
    static final String ETHNICITY = "http://hl7.org/fhir/us/core/StructureDefinition/us-core-ethnicity";

    void applyTo(Patient patient) {
        apply(patient.getExtension(), RACE, race);
        apply(patient.getExtension(), ETHNICITY, ethnicity);
    }

    /** All other extensions stay, in the same order. */
    private static void apply(List<Extension> extensions, String url, FieldValue<Extension> said) {
        switch (said) {
            case FieldValue.Absent<Extension>() -> { }
            case FieldValue.Deleted<Extension>() -> extensions.removeIf(known -> url.equals(known.getUrl()));
            case FieldValue.Present<Extension>(var extension) -> {
                int position = 0;
                while (position < extensions.size() && !url.equals(extensions.get(position).getUrl())) {
                    position++;
                }
                extensions.removeIf(known -> url.equals(known.getUrl()));
                extensions.add(position, extension.copy());
            }
        }
    }
}
