package io.github.mirotol.carebridge.fhir;

import java.util.List;

import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Patient;
import org.springframework.stereotype.Service;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.client.exceptions.FhirClientConnectionException;
import ca.uhn.fhir.rest.gclient.ICriterion;
import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;

/** Finds patients on the FHIR server. */
@Service
public class PatientDirectory {

    /** Results beyond the first page are not fetched yet. The operator UI will need real paging. */
    static final int MAX_RESULTS = 50;

    private final IGenericClient client;

    PatientDirectory(IGenericClient client) {
        this.client = client;
    }

    /** Matches the start of the family name, ignoring case and accents, as FHIR string search does. */
    public List<PatientSummary> findByFamilyName(String familyName) {
        return search(Patient.FAMILY.matches().value(familyName));
    }

    /** Returns a list because FHIR does not guarantee that a business identifier is unique. */
    public List<PatientSummary> findByIdentifier(PatientIdentifier identifier) {
        return search(Patient.IDENTIFIER.exactly().systemAndCode(identifier.system(), identifier.value()));
    }

    private List<PatientSummary> search(ICriterion<?> criterion) {
        try {
            Bundle results = client.search()
                    .forResource(Patient.class)
                    .where(criterion)
                    .count(MAX_RESULTS)
                    .returnBundle(Bundle.class)
                    .execute();
            return results.getEntry().stream()
                    .map(Bundle.BundleEntryComponent::getResource)
                    // A search Bundle may also contain an OperationOutcome with warnings.
                    .filter(Patient.class::isInstance)
                    .map(Patient.class::cast)
                    .map(PatientSummaryMapper::toSummary)
                    .toList();
        } catch (FhirClientConnectionException e) {
            throw new FhirServerException("Could not reach the FHIR server at " + client.getServerBase(), e);
        } catch (BaseServerResponseException e) {
            throw new FhirServerException("The FHIR server answered with HTTP " + e.getStatusCode(), e);
        }
    }
}
