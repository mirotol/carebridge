package io.github.mirotol.carebridge.mapping;

import java.util.List;

import org.hl7.fhir.r4.model.Base;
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
 * @param statusCode     OBX-11 as sent
 * @param status         what OBX-11 means in FHIR. {@link ResultRules} decides whether the result gets it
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

    /**
     * @param newStatus from {@link ResultRules}, because it also depends on what the observation was before
     * @param encounter null if the visit is not known. A link that exists then stays
     */
    public void applyTo(
            Observation observation, ObservationStatus newStatus, Reference patient, Reference encounter) {
        Observation before = observation.copy();
        observation.setStatus(newStatus);
        // Somebody may have acted on a withdrawn result, so everybody must still be able to see what it said.
        if (newStatus != ObservationStatus.ENTEREDINERROR) {
            applyFields(observation, patient, encounter);
            explainMissingValue(observation, before);
        } else if (!observation.equalsDeep(before) && lacksReason(observation)) {
            observation.setDataAbsentReason(MissingValues.unknown());
        }
    }

    private void applyFields(Observation observation, Reference patient, Reference encounter) {
        if (observation.getIdentifier().stream().noneMatch(known -> Identifiers.isSame(known, identifier))) {
            observation.addIdentifier(Identifiers.toIdentifier(identifier));
        }
        observation.setCode(code.copy());
        observation.setSubject(patient);
        if (encounter != null) {
            observation.setEncounter(encounter);
        }
        if (category != null && observation.getCategory().stream()
                .noneMatch(known -> known.hasCoding(category.getSystem(), category.getCode()))) {
            observation.addCategory(new CodeableConcept(category.copy()));
        }
        applyContentTo(observation);
        if (observation.getStatus() == ObservationStatus.CANCELLED) {
            // There will be no result, so a preliminary one must not look as if it still counted.
            clearOutcome(observation);
        }
    }

    /**
     * US Core demands a value or a reason why there is none, and FHIR allows the reason only without a value. A reason
     * from another system says more than ours, so it stays until there is a value or another flag. If the message
     * changes nothing else, a missing reason is not added.
     *
     * @see <a href="https://hl7.org/fhir/R4/observation.html#invs">Observation, rule obs-6</a>
     */
    private static void explainMissingValue(Observation observation, Observation before) {
        if (observation.hasValue()) {
            observation.setDataAbsentReason(null);
            return;
        }
        if (observation.equalsDeep(before)) {
            return;
        }
        CodeableConcept known = observation.getDataAbsentReason();
        boolean hasOtherFlag = observation.hasInterpretation()
                && !Base.compareDeep(before.getInterpretation(), observation.getInterpretation(), true);
        if (hasOtherFlag || MissingValues.isUnknown(known) || MissingValues.isNotKnownYet(known)) {
            observation.setDataAbsentReason(null);
        }
        if (lacksReason(observation)) {
            // For the others we cannot tell more. X says "cannot be obtained", which is not the same as "not
            // performed", and a flag alone does not say why the value was left out.
            observation.setDataAbsentReason(observation.getStatus() == ObservationStatus.REGISTERED
                    ? MissingValues.notKnownYet() : MissingValues.unknown());
        }
    }

    /** The parts of a result can have the values instead. CareBridge writes none, but another system may. */
    private static boolean lacksReason(Observation observation) {
        return !observation.hasValue() && !observation.hasDataAbsentReason()
                && !observation.hasComponent() && !observation.hasHasMember();
    }

    /**
     * Whether the result says the same before and after this message: value, abnormal flags, reference range
     * and time. Other things, such as the name of the test, may be written differently.
     */
    boolean hasSameContentAs(Observation existing) {
        Observation after = existing.copy();
        applyContentTo(after);
        return Base.compareDeep(existing.getValue(), after.getValue(), true)
                && Base.compareDeep(existing.getInterpretation(), after.getInterpretation(), true)
                && Base.compareDeep(existing.getReferenceRange(), after.getReferenceRange(), true)
                && DateTimes.isSame(existing.getEffective(), after.getEffective());
    }

    /** Whether anything that matters about the result becomes different. */
    public boolean changes(Observation existing, ObservationStatus newStatus) {
        return existing.getStatus() != newStatus || !hasSameContentAs(existing);
    }

    /** Whether the existing result has a value, and this message has only flags to put in its place. */
    boolean wouldLoseTheValueOf(Observation existing) {
        return hasOutcome() && value instanceof FieldValue.Absent && existing.hasValue();
    }

    private void applyContentTo(Observation observation) {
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
        clearOutcome(observation);
        observation.setValue(value instanceof FieldValue.Present<Type>(var newValue) ? newValue.copy() : null);
        interpretation.forEach(flag -> observation.addInterpretation(new CodeableConcept(flag.copy())));
        if (referenceRange instanceof FieldValue.Present<String>(var text)) {
            observation.addReferenceRange().setText(text);
        }
    }

    private static void clearOutcome(Observation observation) {
        observation.setValue(null);
        observation.setInterpretation(null);
        observation.setReferenceRange(null);
    }
}
