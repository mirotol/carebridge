package io.github.mirotol.carebridge.fhir;

import java.util.List;
import java.util.Objects;
import java.util.function.Function;

import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Reference;

final class LabReportMapper {

    private static final String FILLER_ORDER_NUMBER = "FILL";

    private LabReportMapper() {
    }

    /** @param resolve finds the observation that a report refers to, or returns null */
    static LabReport toReport(DiagnosticReport report, Function<Reference, Observation> resolve) {
        return new LabReport(
                report.getIdElement().getIdPart(),
                orderNumbers(report),
                ValueTexts.ofConcept(report.getCode()),
                report.getStatusElement().getValueAsString(),
                ValueTexts.toTime(report.getEffective()),
                report.getIssuedElement().getValueAsString(),
                report.getResult().stream().map(reference -> toResult(reference, resolve.apply(reference))).toList(),
                report.hasConclusion() || report.hasConclusionCode() || report.hasPresentedForm() || report.hasMedia()
                        || report.hasImagingStudy() || report.hasModifierExtension());
    }

    private static List<LabReport.OrderNumber> orderNumbers(DiagnosticReport report) {
        return report.getIdentifier().stream()
                .filter(identifier ->
                        identifier.getType().hasCoding(PatientSummaryMapper.IDENTIFIER_TYPE, FILLER_ORDER_NUMBER))
                .filter(Identifier::hasValue)
                .map(identifier -> new LabReport.OrderNumber(identifier.getSystem(), identifier.getValue()))
                .toList();
    }

    private static LabReport.Result toResult(Reference reference, Observation observation) {
        if (observation == null) {
            return new LabReport.Result(
                    false, reference.getDisplay(), null, null, null, List.of(), List.of(), null, false);
        }
        LabReport.Time observed = ValueTexts.toTime(observation.getEffective());
        return new LabReport.Result(
                true,
                ValueTexts.ofConcept(observation.getCode()),
                observation.getStatusElement().getValueAsString(),
                observation.hasValue() ? ValueTexts.toValue(observation.getValue()) : null,
                ValueTexts.ofAbsentReason(observation.getDataAbsentReason()),
                observation.getInterpretation().stream()
                        .map(ValueTexts::ofConcept).filter(Objects::nonNull).toList(),
                observation.getReferenceRange().stream()
                        .map(ValueTexts::ofReferenceRange).filter(Objects::nonNull).toList(),
                observed,
                observation.hasComponent() || observation.hasHasMember() || observation.hasNote()
                        // FHIR does not allow to ignore a modifier extension without saying so.
                        || observation.hasModifierExtension()
                        // A schedule instead of a time.
                        || observation.hasEffective() && observed == null);
    }
}
