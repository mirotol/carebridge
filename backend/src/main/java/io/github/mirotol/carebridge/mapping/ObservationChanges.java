package io.github.mirotol.carebridge.mapping;

import java.util.List;

import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Observation.ObservationStatus;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Type;

import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.hl7.FieldValue;

/**
 * What a message says about one result. Like {@link AdmissionChanges}, it is applied to the observation
 * that exists, or to an empty one.
 *
 * @param location       the segment that it comes from, such as "OBX[2]", for problems found while writing
 * @param identifier     made by CareBridge, see {@link io.github.mirotol.carebridge.hl7.LabResult}
 * @param statusCode     OBX-11 as sent. D and W have the same FHIR status, but do not mean the same
 * @param category       null if FHIR has no category that fits
 * @param interpretation empty if the message has no abnormal flag that we know
 */
public record ObservationChanges(
        String location,
        AssignedIdentifier identifier,
        String statusCode,
        ObservationStatus status,
        CodeableConcept code,
        Coding category,
        FieldValue<Type> value,
        List<Coding> interpretation,
        FieldValue<String> referenceRange,
        FieldValue<Type> effective) {

    public ObservationChanges {
        interpretation = List.copyOf(interpretation);
    }

    /** Whether the message says how the test turned out. If not, it says only something about the status. */
    public boolean hasOutcome() {
        return value instanceof FieldValue.Present || !interpretation.isEmpty();
    }

    /** @param encounter null if the visit is not known. A link that exists then stays */
    public void applyTo(Observation observation, Reference patient, Reference encounter) {
        if (observation.getIdentifier().stream().noneMatch(known -> Identifiers.isSame(known, identifier))) {
            observation.addIdentifier(Identifiers.toIdentifier(identifier));
        }
        observation.setStatus(status);
        observation.setCode(code.copy());
        observation.setSubject(patient);
        if (encounter != null) {
            observation.setEncounter(encounter);
        }
        if (category != null && observation.getCategory().stream()
                .noneMatch(known -> known.hasCoding(category.getSystem(), category.getCode()))) {
            observation.addCategory(new CodeableConcept(category.copy()));
        }
        switch (effective) {
            case FieldValue.Absent<Type>() -> { }
            case FieldValue.Deleted<Type>() -> observation.setEffective(null);
            case FieldValue.Present<Type>(var time) -> observation.setEffective(time.copy());
        }
        if (hasOutcome()) {
            replaceOutcome(observation);
        } else if (value instanceof FieldValue.Deleted) {
            observation.setValue(null);
        }
    }

    /**
     * The value, its abnormal flags and its reference range belong together. If a new value came without a
     * flag and the old flag stayed, the observation would call a normal value high.
     */
    private void replaceOutcome(Observation observation) {
        observation.setValue(value instanceof FieldValue.Present<Type>(var newValue) ? newValue.copy() : null);
        // FHIR allows a reason for a missing value only if there is none.
        observation.setDataAbsentReason(null);
        observation.setInterpretation(null);
        interpretation.forEach(flag -> observation.addInterpretation(new CodeableConcept(flag.copy())));
        observation.setReferenceRange(null);
        if (referenceRange instanceof FieldValue.Present<String>(var text)) {
            observation.addReferenceRange().setText(text);
        }
    }
}
