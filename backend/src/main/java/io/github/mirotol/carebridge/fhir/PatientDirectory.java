package io.github.mirotol.carebridge.fhir;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import org.hl7.fhir.instance.model.api.IBaseBundle;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Encounter;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Resource;
import org.springframework.stereotype.Service;

import ca.uhn.fhir.rest.api.CacheControlDirective;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.gclient.ICriterion;
import ca.uhn.fhir.rest.gclient.IQuery;
import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;

/** Finds patients and their visits on the FHIR server. */
@Service
public class PatientDirectory {

    /** There are no further pages. A person who gets this many results is asked to refine the search. */
    static final int MAX_RESULTS = 50;

    /** What FHIR R4 allows as a resource ID: https://hl7.org/fhir/R4/datatypes.html#id */
    private static final Pattern RESOURCE_ID = Pattern.compile("[A-Za-z0-9\\-.]{1,64}");

    private final IGenericClient client;

    PatientDirectory(IGenericClient client) {
        this.client = client;
    }

    /** Matches the start of the family name, ignoring case and accents, as FHIR string search does. */
    public PatientMatches findByFamilyName(String familyName) {
        return findPatients(Patient.FAMILY.matches().value(familyName));
    }

    /** Can find several patients, because FHIR does not guarantee that a business identifier is unique. */
    public PatientMatches findByIdentifier(PatientIdentifier identifier) {
        return findPatients(Patient.IDENTIFIER.exactly().systemAndCode(identifier.system(), identifier.value()));
    }

    /**
     * Returns nothing if the patient is unknown or deleted, or if no patient could have this ID.
     *
     * <p>Searches for the ID instead of reading the address of the patient. A read answers 404 for an
     * unknown patient, but a wrong server address does too, and that must not look like a missing patient.
     */
    public Optional<PatientDetails> find(String resourceId) {
        return findPatient(resourceId).map(this::withVisits);
    }

    /** Like {@link #find}, without the visits. */
    Optional<Patient> findPatient(String resourceId) {
        if (!RESOURCE_ID.matcher(resourceId).matches()) {
            return Optional.empty();
        }
        return search(Patient.class, client.search()
                .forResource(Patient.class)
                .where(Patient.RES_ID.exactly().code(resourceId)))
                .resources().stream().findFirst();
    }

    private PatientDetails withVisits(Patient patient) {
        Results<Encounter> visits = search(Encounter.class, client.search()
                .forResource(Encounter.class)
                .where(Encounter.PATIENT.hasId(patient.getIdElement().getIdPart()))
                // By start time. HAPI puts visits without one last.
                .sort().descending(Encounter.DATE));
        return new PatientDetails(
                PatientSummaryMapper.toSummary(patient),
                PatientContactMapper.addresses(patient),
                PatientContactMapper.contacts(patient),
                visits.resources().stream().map(VisitMapper::toVisit).toList(),
                visits.hasMore());
    }

    /** The criterion is a name or a record number, so it goes in the body (see {@link SearchInBody}). */
    private PatientMatches findPatients(ICriterion<?> criterion) {
        // One more than is shown, to find out whether there are more.
        Results<Patient> patients = resultsOf(Patient.class,
                SearchInBody.execute(client, Patient.class, criterion, MAX_RESULTS + 1));
        return new PatientMatches(
                patients.resources().stream().map(PatientSummaryMapper::toSummary).toList(), patients.hasMore());
    }

    record Results<T>(List<T> resources, boolean hasMore) {
    }

    private static <T extends Resource> Results<T> search(Class<T> type, IQuery<IBaseBundle> query) {
        return resultsOf(type, execute(query));
    }

    static Bundle execute(IQuery<IBaseBundle> query) {
        try {
            return query
                    // One more than is shown, to find out whether there are more.
                    .count(MAX_RESULTS + 1)
                    .cacheControl(fresh())
                    .returnBundle(Bundle.class)
                    .execute();
        } catch (BaseServerResponseException e) {
            throw FhirServerException.from(e);
        }
    }

    static <T extends Resource> Results<T> resultsOf(Class<T> type, Bundle bundle) {
        List<T> found = resources(type, bundle);
        // A server may return fewer than we asked for. Then only the link to the next page shows that
        // there are more.
        boolean hasMore = found.size() > MAX_RESULTS || bundle.getLink(IBaseBundle.LINK_NEXT) != null;
        return new Results<>(found.stream().limit(MAX_RESULTS).toList(), hasMore);
    }

    static <T extends Resource> List<T> resources(Class<T> type, Bundle bundle) {
        return bundle.getEntry().stream()
                .map(Bundle.BundleEntryComponent::getResource)
                // A search Bundle may also contain an OperationOutcome with warnings.
                .filter(type::isInstance)
                .map(type::cast)
                .toList();
    }

    /**
     * HAPI may otherwise repeat the result of the same search from up to a minute ago, and not show
     * something that has just been written.
     */
    private static CacheControlDirective fresh() {
        return new CacheControlDirective().setNoCache(true);
    }
}
