package io.github.mirotol.carebridge.fhir;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DiagnosticReport;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Reference;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;
import io.github.mirotol.carebridge.mapping.ServiceSectionCodes;

/**
 * Finds the laboratory reports of a patient with all their results.
 *
 * <p>FHIR uses DiagnosticReport for much more, such as the notes of a doctor, X-rays and questionnaires. Only reports
 * whose category is a section of a laboratory are included. Base FHIR does not require a category, so a laboratory
 * report without one is not found. CareBridge itself always writes one.
 */
@Service
public class LabReportDirectory {

    private final IGenericClient client;
    private final PatientDirectory patients;

    LabReportDirectory(
            @Qualifier(FhirClientConfiguration.TOLERANT_CLIENT) IGenericClient client, PatientDirectory patients) {
        this.client = client;
        this.patients = patients;
    }

    /** Returns nothing if there is no such patient, which is not the same as a patient without reports. */
    public Optional<LabReports> findByPatient(String patientId) {
        return patients.findPatient(patientId).map(patient -> findReports(patientId));
    }

    private LabReports findReports(String patientId) {
        Bundle bundle = PatientDirectory.execute(client.search()
                .forResource(DiagnosticReport.class)
                .where(DiagnosticReport.PATIENT.hasId(patientId))
                .and(DiagnosticReport.CATEGORY.exactly()
                        .codings(ServiceSectionCodes.laboratorySections().toArray(Coding[]::new)))
                // Brings the results in the same answer, instead of one request for each.
                .include(DiagnosticReport.INCLUDE_RESULT)
                // By the time of the observation. HAPI puts reports without one last.
                .sort().descending(DiagnosticReport.DATE));
        PatientDirectory.Results<DiagnosticReport> found = PatientDirectory.resultsOf(DiagnosticReport.class, bundle);
        Map<String, Observation> results = results(bundle, found.resources());
        return new LabReports(
                found.resources().stream()
                        .map(report -> LabReportMapper.toReport(report, reference -> resolve(reference, results)))
                        .toList(),
                found.hasMore());
    }

    /**
     * Every result of the reports, by ID. A server may leave out included resources: HAPI stops after 1,000 for each
     * answer and does not say so. Those are asked for by ID.
     */
    private Map<String, Observation> results(Bundle bundle, List<DiagnosticReport> reports) {
        var results = new HashMap<String, Observation>();
        PatientDirectory.resources(Observation.class, bundle).forEach(result -> results.put(idOf(result), result));
        Set<String> missing = reports.stream().map(DiagnosticReport::getResult).flatMap(Collection::stream)
                .map(LabReportDirectory::localId).filter(Objects::nonNull)
                .filter(id -> !results.containsKey(id)).collect(Collectors.toSet());
        try {
            ResourceWriter.findAllById(client, Observation.class, missing)
                    .forEach(result -> results.put(idOf(result), result));
        } catch (BaseServerResponseException e) {
            throw FhirServerException.from(e);
        }
        return results;
    }

    private static Observation resolve(Reference reference, Map<String, Observation> results) {
        // The report contains the result itself. Only then is the FHIR library's own match safe: it compares just the
        // IDs, so a reference to another server could get the result of somebody else from this one.
        if (reference.getReferenceElement().isLocal()) {
            return reference.getResource() instanceof Observation contained ? contained : null;
        }
        return results.get(localId(reference));
    }

    /** Null for a result on another server: there may be one with the same ID here, about somebody else. */
    private static String localId(Reference reference) {
        var id = reference.getReferenceElement();
        return id.isAbsolute() || id.isLocal() ? null : id.getIdPart();
    }

    private static String idOf(Observation observation) {
        return observation.getIdElement().getIdPart();
    }
}
