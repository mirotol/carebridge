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
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.DiagnosticReport.DiagnosticReportStatus;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Observation.ObservationStatus;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.springframework.stereotype.Service;

import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.mapping.LabResultsChanges;
import io.github.mirotol.carebridge.mapping.ObservationChanges;
import io.github.mirotol.carebridge.mapping.ReportChanges;
import io.github.mirotol.carebridge.mapping.ReportRules;
import io.github.mirotol.carebridge.mapping.ResultRules;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/**
 * Writes lab results to the FHIR server: reads what is there, applies the changes, and sends all reports and
 * observations of the message in one transaction, so that nobody sees a report without some of its results.
 * The patient and the visit are only looked up, never created or changed.
 *
 * <p>{@link ResultRules} and {@link ReportRules} decide what may happen to a result that exists. They run on
 * what was just read, and again after every conflict, so a result that somebody else has released in the
 * meantime is protected too.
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

        KnownResults known = findResults(changes);
        List<PlannedReport> plan = plan(changes, patient, known);
        List<MessageIssue> issues = plan.stream().flatMap(PlannedReport::issues).toList();
        if (issues.stream().anyMatch(MessageIssue::isError)) {
            // The warnings say what was done, and nothing is.
            return issues.stream().filter(MessageIssue::isError).toList();
        }

        Reference encounter = visits.size() == 1 ? referenceTo(visits.getFirst()) : null;
        PendingWrites writes = writes(plan, referenceTo(patient), encounter);
        resources.send(writes);
        return Stream.of(issues, writes.warnings(), visitWarnings(changes, visits)).flatMap(List::stream).toList();
    }

    /**
     * What the server already has.
     *
     * @param reports      by the identifiers in the message. One for each is normal
     * @param observations in the same way
     * @param others       by ID, the status of every result that one of the reports has, but that the message does
     *                     not mention. The status of a report depends on them too
     */
    private record KnownResults(
            Map<AssignedIdentifier, List<DiagnosticReport>> reports,
            Map<AssignedIdentifier, List<Observation>> observations,
            Map<String, ObservationStatus> others) {

        List<DiagnosticReport> of(ReportChanges change) {
            return reports.getOrDefault(change.identifier(), List.of());
        }

        List<Observation> of(ObservationChanges change) {
            return observations.getOrDefault(change.identifier(), List.of());
        }
    }

    private KnownResults findResults(LabResultsChanges changes) {
        List<DiagnosticReport> reports = resources.findAll(DiagnosticReport.class, DiagnosticReport.IDENTIFIER,
                changes.reports().stream().map(ReportChanges::identifier).toList());
        List<Observation> observations = resources.findAll(Observation.class, Observation.IDENTIFIER,
                changes.reports().stream().flatMap(report -> report.observations().stream())
                        .map(ObservationChanges::identifier).toList());
        Set<String> others = reports.stream().flatMap(LabResultsWriter::resultIds).collect(Collectors.toSet());
        observations.forEach(observation -> others.remove(idOf(observation)));
        var statuses = new HashMap<String, ObservationStatus>();
        resources.findAllById(Observation.class, others)
                .forEach(observation -> statuses.put(idOf(observation), observation.getStatus()));
        return new KnownResults(byIdentifier(DiagnosticReport::getIdentifier, reports),
                byIdentifier(Observation::getIdentifier, observations), statuses);
    }

    private static Stream<String> resultIds(DiagnosticReport report) {
        return report.getResult().stream()
                .map(result -> result.getReferenceElement().getIdPart())
                .filter(Objects::nonNull);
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

    /**
     * What will happen to one result.
     *
     * @param existing null if it is not on the server
     * @param status   null if it stays as it is, or is not created
     * @param issue    null if there is none
     */
    private record PlannedResult(
            ObservationChanges change, Observation existing, ObservationStatus status, MessageIssue issue) {

        /** Null if there will be no such result. */
        ObservationStatus statusAfter() {
            return status != null || existing == null ? status : existing.getStatus();
        }

        /** Whether the report has something new to say because of this result. */
        boolean isNews() {
            return status != null && (existing == null || change.changes(existing, status));
        }
    }

    /**
     * What will happen to one report and its results.
     *
     * @param existing null if it is not on the server
     * @param status   null if it is not written
     * @param problems about the report only
     */
    private record PlannedReport(ReportChanges change, DiagnosticReport existing, DiagnosticReportStatus status,
            List<PlannedResult> results, List<MessageIssue> problems) {

        Stream<MessageIssue> issues() {
            return Stream.concat(
                    problems.stream(), results.stream().map(PlannedResult::issue).filter(Objects::nonNull));
        }
    }

    /** Looks at everything, also after the first problem, so that the sender learns about all of them at once. */
    private static List<PlannedReport> plan(LabResultsChanges changes, Patient patient, KnownResults known) {
        return changes.reports().stream().map(report -> plan(report, patient, known)).toList();
    }

    private static PlannedReport plan(ReportChanges change, Patient patient, KnownResults known) {
        List<PlannedResult> results = change.observations().stream()
                .map(observation -> plan(observation, known.of(observation), patient))
                .toList();
        List<DiagnosticReport> found = known.of(change);
        if (found.size() > 1) {
            return refused(change, results, "More than one report has this order number");
        }
        DiagnosticReport existing = found.isEmpty() ? null : found.getFirst();
        if (existing != null && !PatientChecks.isAbout(patient, existing.getSubject())) {
            return refused(change, results, "The report with this order number belongs to another patient");
        }
        if (existing == null && !results.isEmpty()
                && results.stream().allMatch(result -> result.statusAfter() == null)) {
            // The message only withdraws results that are not there. An empty report would be no help.
            return new PlannedReport(change, null, null, results, List.of());
        }
        var statuses = new ArrayList<ObservationStatus>();
        results.stream().map(PlannedResult::statusAfter).filter(Objects::nonNull).forEach(statuses::add);
        if (existing != null) {
            Set<String> mentioned = results.stream().map(PlannedResult::existing).filter(Objects::nonNull)
                    .map(LabResultsWriter::idOf).collect(Collectors.toSet());
            // Null for one that the server does not have, so that the report is not withdrawn by mistake.
            resultIds(existing).filter(id -> !mentioned.contains(id)).map(known.others()::get).forEach(statuses::add);
        }
        ReportRules.Decision decision = ReportRules.decide(
                change, existing, statuses, results.stream().anyMatch(PlannedResult::isNews));
        return new PlannedReport(change, existing, decision.status(), results, decision.issues());
    }

    private static PlannedReport refused(ReportChanges change, List<PlannedResult> results, String description) {
        return new PlannedReport(change, null, null, results,
                List.of(MessageIssue.error(AMBIGUOUS_RESULT, change.location(), description)));
    }

    private static PlannedResult plan(ObservationChanges change, List<Observation> found, Patient patient) {
        if (found.size() > 1) {
            return refused(change, "This result is on the FHIR server more than once");
        }
        Observation existing = found.isEmpty() ? null : found.getFirst();
        if (existing != null && !PatientChecks.isAbout(patient, existing.getSubject())) {
            return refused(change, "The result with this order number, test and sub-ID belongs to another patient");
        }
        ResultRules.Decision decision = ResultRules.decide(change, existing);
        return new PlannedResult(change, existing, decision.status(), decision.issue());
    }

    private static PlannedResult refused(ObservationChanges change, String description) {
        return new PlannedResult(
                change, null, null, MessageIssue.error(AMBIGUOUS_RESULT, change.location(), description));
    }

    private PendingWrites writes(List<PlannedReport> plan, Reference patient, Reference encounter) {
        var writes = new PendingWrites();
        for (PlannedReport report : plan) {
            if (report.status() == null) {
                continue;
            }
            var results = new ArrayList<Reference>();
            for (PlannedResult result : report.results()) {
                if (result.status() != null) {
                    results.add(add(writes, result.existing(), new Observation(), result.change().location(),
                            result.change().identifier(), patient, resource ->
                                    result.change().applyTo(resource, result.status(), patient, encounter)));
                } else if (result.existing() != null) {
                    results.add(referenceTo(result.existing()));
                }
            }
            add(writes, report.existing(), new DiagnosticReport(), report.change().location(),
                    report.change().identifier(), patient, resource ->
                            report.change().applyTo(resource, report.status(), patient, encounter, results));
        }
        return writes;
    }

    /**
     * Adds the resource to what is written, if there is anything to write.
     *
     * @param existing what the server has, or null
     * @param empty    what to fill if it has nothing
     * @param location the segment that the change comes from
     * @return a reference to the resource, for others in the same transaction
     */
    private <T extends Resource> Reference add(PendingWrites writes, T existing, T empty, String location,
            AssignedIdentifier identifier, Reference patient, Consumer<T> change) {
        if (existing == null) {
            change.accept(empty);
            return resources.addCreate(writes, empty, location, sameResult(identifier, patient));
        }
        Resource before = existing.copy();
        change.accept(existing);
        resources.addUpdateIfChanged(writes, before, existing, location);
        return referenceTo(existing);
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
        return new Reference(resource.fhirType() + "/" + idOf(resource));
    }

    private static String idOf(Resource resource) {
        return resource.getIdElement().getIdPart();
    }
}
