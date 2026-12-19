package io.github.mirotol.carebridge.fhir;

import static io.github.mirotol.carebridge.fhir.ResourceWriter.identifiedBy;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.AMBIGUOUS_RESULT;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.AMBIGUOUS_VISIT;
import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.UNKNOWN_VISIT;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.springframework.stereotype.Service;

import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.mapping.LabResultsChanges;
import io.github.mirotol.carebridge.mapping.ObservationChanges;
import io.github.mirotol.carebridge.mapping.ReportChanges;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/**
 * Writes lab results to the FHIR server: reads what is there, applies the changes, and sends all reports and
 * observations of the message in one transaction, so that nobody sees a report without some of its results.
 * The patient and the visit are only looked up, never created or changed.
 *
 * <p>Writing the same results again changes nothing, for the same reasons as in {@link AdmissionWriter}.
 */
@Service
public class LabResultsWriter {

    private final ResourceWriter resources;

    LabResultsWriter(ResourceWriter resources) {
        this.resources = resources;
    }

    /**
     * Returns what somebody should know. If one of the issues is an error, nothing has been written. If there
     * are only warnings, or none at all, everything has.
     *
     * @throws UnknownPatientException  if the patient is not on the server. Nothing has been written
     * @throws FhirServerException      if the server gives no usable answer or refuses the results
     * @throws InvalidResourceException if a report or an observation would not be valid FHIR
     */
    public List<MessageIssue> write(LabResultsChanges changes) {
        return resources.repeatAfterConflict(() -> readMergeWrite(changes));
    }

    private List<MessageIssue> readMergeWrite(LabResultsChanges changes) {
        List<Patient> patients = resources.find(Patient.class, Patient.IDENTIFIER, changes.medicalRecordNumber());
        if (patients.isEmpty()) {
            throw new UnknownPatientException();
        }
        if (patients.size() > 1) {
            return List.of(PatientChecks.SEVERAL_PATIENTS);
        }
        Patient patient = patients.getFirst();
        if (changes.contradictsBirthDateOf(patient)) {
            return List.of(PatientChecks.OTHER_BIRTH_DATE);
        }

        List<Encounter> visits = changes.visitNumber() == null ? List.of()
                : resources.find(Encounter.class, Encounter.IDENTIFIER, changes.visitNumber());
        if (visits.size() == 1 && !PatientChecks.isAbout(patient, visits.getFirst().getSubject())) {
            return List.of(PatientChecks.VISIT_OF_OTHER_PATIENT);
        }

        var known = new KnownResults(
                byIdentifier(DiagnosticReport::getIdentifier, resources.findAll(
                        DiagnosticReport.class, DiagnosticReport.IDENTIFIER, changes.reports().stream()
                                .map(ReportChanges::identifier).toList())),
                byIdentifier(Observation::getIdentifier, resources.findAll(
                        Observation.class, Observation.IDENTIFIER, changes.reports().stream()
                                .flatMap(report -> report.observations().stream())
                                .map(ObservationChanges::identifier).toList())));
        List<MessageIssue> doubts = doubts(changes, patient, known);
        if (!doubts.isEmpty()) {
            return doubts;
        }

        Reference encounter = visits.size() == 1 ? referenceTo(visits.getFirst()) : null;
        resources.send(transaction(changes, referenceTo(patient), encounter, known));
        return visitWarnings(changes, visits);
    }

    /** What the server already has, by the identifiers in the message. One resource each is normal. */
    private record KnownResults(
            Map<AssignedIdentifier, List<DiagnosticReport>> reports,
            Map<AssignedIdentifier, List<Observation>> observations) {

        List<DiagnosticReport> of(ReportChanges change) {
            return reports.getOrDefault(change.identifier(), List.of());
        }

        List<Observation> of(ObservationChanges change) {
            return observations.getOrDefault(change.identifier(), List.of());
        }
    }

    private static <T> Map<AssignedIdentifier, List<T>> byIdentifier(
            Function<T, List<Identifier>> identifiers, Collection<T> found) {
        var result = new HashMap<AssignedIdentifier, List<T>>();
        for (T resource : found) {
            identifiers.apply(resource).stream()
                    .map(identifier -> new AssignedIdentifier(identifier.getSystem(), identifier.getValue()))
                    .distinct()
                    .forEach(identifier -> result.computeIfAbsent(identifier, key -> new ArrayList<>()).add(resource));
        }
        return result;
    }

    /** Every report and result that must not be written. A single one stops the whole message. */
    private static List<MessageIssue> doubts(LabResultsChanges changes, Patient patient, KnownResults known) {
        var doubts = new ArrayList<MessageIssue>();
        for (ReportChanges report : changes.reports()) {
            doubts.addAll(doubts(report, known.of(report), patient));
            for (ObservationChanges observation : report.observations()) {
                doubts.addAll(doubts(observation, known.of(observation), patient));
            }
        }
        return doubts;
    }

    /** The place for rules about what may replace the status of a report that exists. There are none yet. */
    private static List<MessageIssue> doubts(ReportChanges change, List<DiagnosticReport> existing, Patient patient) {
        if (existing.size() > 1) {
            return List.of(MessageIssue.error(AMBIGUOUS_RESULT, change.location(),
                    "More than one report has this order number"));
        }
        if (!existing.isEmpty() && !PatientChecks.isAbout(patient, existing.getFirst().getSubject())) {
            return List.of(MessageIssue.error(AMBIGUOUS_RESULT, change.location(),
                    "The report with this order number belongs to another patient"));
        }
        return List.of();
    }

    /** The place for rules about what may replace a result that exists, such as a final one. There are none yet. */
    private static List<MessageIssue> doubts(ObservationChanges change, List<Observation> existing, Patient patient) {
        if (existing.size() > 1) {
            return List.of(MessageIssue.error(AMBIGUOUS_RESULT, change.location(),
                    "This result is on the FHIR server more than once"));
        }
        if (!existing.isEmpty() && !PatientChecks.isAbout(patient, existing.getFirst().getSubject())) {
            return List.of(MessageIssue.error(AMBIGUOUS_RESULT, change.location(),
                    "The result with this order number, test and sub-ID belongs to another patient"));
        }
        return List.of();
    }

    private Bundle transaction(
            LabResultsChanges changes, Reference patient, Reference encounter, KnownResults known) {
        var transaction = new Bundle().setType(Bundle.BundleType.TRANSACTION);
        for (ReportChanges change : changes.reports()) {
            var results = new ArrayList<Reference>();
            for (ObservationChanges observation : change.observations()) {
                results.add(add(transaction, known.of(observation), new Observation(), observation.identifier(),
                        patient, resource -> observation.applyTo(resource, patient, encounter)));
            }
            add(transaction, known.of(change), new DiagnosticReport(), change.identifier(),
                    patient, resource -> change.applyTo(resource, patient, encounter, results));
        }
        return transaction;
    }

    /**
     * Adds the resource to the transaction, if there is anything to write.
     *
     * @param existing what the server has, at most one
     * @param empty    what to fill if it has none
     * @return a reference to the resource, for others in the same transaction
     */
    private <T extends Resource> Reference add(Bundle transaction, List<T> existing, T empty,
            AssignedIdentifier identifier, Reference patient, Consumer<T> change) {
        if (existing.isEmpty()) {
            change.accept(empty);
            return resources.addCreate(transaction, empty, sameResult(identifier, patient));
        }
        T resource = existing.getFirst();
        Resource before = resource.copy();
        change.accept(resource);
        resources.addUpdateIfChanged(transaction, before, resource);
        return referenceTo(resource);
    }

    /**
     * Includes the patient. With the identifier alone, the server would link this report to a result of somebody
     * else that was created a moment ago, before we could see it. Now it creates a second result instead, and the
     * next message about it is rejected for review.
     */
    private static String sameResult(AssignedIdentifier identifier, Reference patient) {
        return identifiedBy(identifier) + "&subject=" + patient.getReference();
    }

    /** A result is worth having without its visit, but a wrong link would mislead. */
    private static List<MessageIssue> visitWarnings(LabResultsChanges changes, List<Encounter> visits) {
        if (changes.visitNumber() == null || visits.size() == 1) {
            return List.of();
        }
        return List.of(visits.isEmpty()
                ? MessageIssue.warning(UNKNOWN_VISIT, "PV1-19",
                        "No visit has this visit number, so the results are not linked to one")
                : MessageIssue.warning(AMBIGUOUS_VISIT, "PV1-19",
                        "More than one visit has this visit number, so the results are not linked to one"));
    }

    private static Reference referenceTo(Resource resource) {
        return new Reference(resource.fhirType() + "/" + resource.getIdElement().getIdPart());
    }
}
