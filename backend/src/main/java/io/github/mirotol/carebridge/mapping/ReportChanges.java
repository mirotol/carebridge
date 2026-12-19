package io.github.mirotol.carebridge.mapping;

import java.util.List;

import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.DiagnosticReport.DiagnosticReportStatus;
import org.hl7.fhir.r4.model.InstantType;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Type;

import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.hl7.FieldValue;

/**
 * What an order in a message says about its report. Like {@link AdmissionChanges}, it is applied to the
 * report that exists, or to an empty one.
 *
 * @param location   the segment that it comes from, such as "OBR[1]", for problems found while writing
 * @param identifier the laboratory's order number
 * @param statusCode OBR-25 as sent
 * @param status     what OBR-25 means in FHIR. {@link ReportRules} decides whether the report gets it
 * @param category   null if the message does not say which part of the laboratory did the work
 */
public record ReportChanges(
        String location,
        AssignedIdentifier identifier,
        String statusCode,
        DiagnosticReportStatus status,
        CodeableConcept code,
        Coding category,
        FieldValue<Type> effective,
        FieldValue<String> issued,
        List<ObservationChanges> observations) {

    public ReportChanges {
        observations = List.copyOf(observations);
    }

    /**
     * @param newStatus from {@link ReportRules}, because it also depends on the report before and on its results
     * @param encounter null if the visit is not known. A link that exists then stays
     * @param results   the observations of this message. Others that the report has stay, because a message
     *                  need not repeat what has not changed
     */
    public void applyTo(DiagnosticReport report, DiagnosticReportStatus newStatus, Reference patient,
            Reference encounter, List<Reference> results) {
        if (report.getIdentifier().stream().noneMatch(known -> Identifiers.isSame(known, identifier))) {
            report.addIdentifier(Identifiers.toIdentifier(identifier, "FILL", "Filler order number"));
        }
        report.setStatus(newStatus);
        report.setCode(code.copy());
        report.setSubject(patient);
        if (encounter != null) {
            report.setEncounter(encounter);
        }
        if (category != null) {
            // Categories from other code systems are not what OBR-24 is about.
            report.getCategory().removeIf(known -> known.getCoding().stream()
                    .anyMatch(coding -> category.getSystem().equals(coding.getSystem())));
            report.addCategory(new CodeableConcept(category.copy()));
        } else if (!report.hasCategory()) {
            report.addCategory(new CodeableConcept(ServiceSectionCodes.laboratory()));
        }
        applyTimeTo(report);
        switch (issued) {
            case FieldValue.Absent<String>() -> { }
            case FieldValue.Deleted<String>() -> report.setIssuedElement(null);
            case FieldValue.Present<String>(var time) -> report.setIssuedElement(new InstantType(time));
        }
        for (Reference result : results) {
            if (report.getResult().stream().noneMatch(known -> result.getReference().equals(known.getReference()))) {
                report.addResult(result);
            }
        }
    }

    boolean changesTheTimeOf(DiagnosticReport existing) {
        DiagnosticReport after = existing.copy();
        applyTimeTo(after);
        return !DateTimes.isSame(existing.getEffective(), after.getEffective());
    }

    private void applyTimeTo(DiagnosticReport report) {
        switch (effective) {
            case FieldValue.Absent<Type>() -> { }
            case FieldValue.Deleted<Type>() -> report.setEffective(null);
            case FieldValue.Present<Type>(var time) -> report.setEffective(time.copy());
        }
    }
}
