package io.github.mirotol.carebridge.fhir;

import java.util.List;

import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Patient;
import org.springframework.stereotype.Service;

import ca.uhn.fhir.rest.api.CacheControlDirective;
import ca.uhn.fhir.rest.client.api.IGenericClient;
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
                    // HAPI may otherwise repeat the result of the same search from up to a minute ago, and
                    // not show a patient who has just been written.
                    .cacheControl(new CacheControlDirective().setNoCache(true))
                    .returnBundle(Bundle.class)
                    .execute();
            return results.getEntry().stream()
                    .map(Bundle.BundleEntryComponent::getResource)
                    // A search Bundle may also contain an OperationOutcome with warnings.
                    .filter(Patient.class::isInstance)
                    .map(Patient.class::cast)
                    .map(PatientSummaryMapper::toSummary)
                    .toList();
        } catch (BaseServerResponseException e) {
            throw FhirServerException.from(e);
        }
    }
}
