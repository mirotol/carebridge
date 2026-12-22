package io.github.mirotol.carebridge.fhir;

import static io.github.mirotol.carebridge.messaging.MessageIssue.Code.PROFILE_NOT_MET;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.hl7.fhir.instance.model.api.IAnyResource;
import org.hl7.fhir.instance.model.api.IBaseBundle;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Bundle.BundleEntryComponent;
import org.hl7.fhir.r4.model.Bundle.HTTPVerb;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.Resource;
import org.springframework.stereotype.Component;

import ca.uhn.fhir.rest.api.CacheControlDirective;
import ca.uhn.fhir.rest.api.SearchStyleEnum;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.gclient.ICriterion;
import ca.uhn.fhir.rest.gclient.TokenClientParam;
import ca.uhn.fhir.rest.param.TokenParam;
import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;
import ca.uhn.fhir.rest.server.exceptions.PreconditionFailedException;
import ca.uhn.fhir.rest.server.exceptions.ResourceVersionConflictException;
import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/**
 * Finds and writes resources of any type without losing what somebody else writes at the same time. The
 * server refuses a write that is based on outdated data, and the caller then starts again from fresh data.
 * What to write, and when to refuse, is up to the caller.
 */
@Component
class ResourceWriter {

    static final int MAX_ATTEMPTS = 5;

    /** The FHIR server that we use also puts as many on one page, so that one search usually takes one request. */
    static final int KEYS_PER_SEARCH = 200;

    private final IGenericClient client;
    private final ResourceValidator validator;

    ResourceWriter(IGenericClient client, ResourceValidator validator) {
        this.client = client;
        this.validator = validator;
    }

    /**
     * Runs the whole sequence of reading, merging and sending, and runs it again if somebody else got in
     * between.
     *
     * @throws FhirServerException if the server gives no usable answer or refuses the request
     */
    <T> T repeatAfterConflict(Supplier<T> readMergeWrite) {
        for (int attempt = 1;; attempt++) {
            try {
                return readMergeWrite.get();
            } catch (ResourceVersionConflictException | PreconditionFailedException e) {
                // Somebody else changed the same resource after we read it. Start again from the new
                // version, or their change would be lost.
                if (attempt == MAX_ATTEMPTS) {
                    throw FhirServerException.from(e);
                }
                pauseBeforeAttempt(attempt + 1);
            } catch (BaseServerResponseException e) {
                throw FhirServerException.from(e);
            }
        }
    }

    /**
     * Returns at most two resources. One is normal and two is already too many. A record number or a visit number,
     * so in the body of the request (see {@link SearchInBody}).
     */
    <T extends Resource> List<T> find(Class<T> type, TokenClientParam parameter, AssignedIdentifier identifier) {
        return find(type, parameter, identifier, 2);
    }

    /** The same with another limit. */
    <T extends Resource> List<T> find(
            Class<T> type, TokenClientParam parameter, AssignedIdentifier identifier, int limit) {
        Bundle results = SearchInBody.execute(
                client, type, parameter.exactly().systemAndCode(identifier.system(), identifier.value()), limit);
        return resources(type, results).toList();
    }

    /**
     * Returns every resource that has one of the identifiers, in no particular order. Takes one request for
     * each {@link #KEYS_PER_SEARCH}, unless the server returns smaller pages.
     */
    <T extends Resource> List<T> findAll(
            Class<T> type, TokenClientParam parameter, Collection<AssignedIdentifier> identifiers) {
        return searchInParts(client, type, identifiers, part -> parameter.exactly().codings(part.stream()
                .map(identifier -> new Coding(identifier.system(), identifier.value(), null))
                .toArray(Coding[]::new)));
    }

    /** Like {@link #findAll}, with the IDs that the server gave the resources. */
    <T extends Resource> List<T> findAllById(Class<T> type, Collection<String> ids) {
        return findAllById(client, type, ids);
    }

    static <T extends Resource> List<T> findAllById(IGenericClient client, Class<T> type, Collection<String> ids) {
        return searchInParts(client, type, ids, part -> IAnyResource.RES_ID.exactly().codes(part));
    }

    private static <T extends Resource, K> List<T> searchInParts(
            IGenericClient client, Class<T> type, Collection<K> keys, Function<List<K>, ICriterion<?>> criterion) {
        var all = List.copyOf(keys);
        // By ID, because a resource with two of the identifiers can be found twice.
        var found = new LinkedHashMap<String, T>();
        for (int start = 0; start < all.size(); start += KEYS_PER_SEARCH) {
            Bundle page = client.search()
                    .forResource(type)
                    .where(criterion.apply(all.subList(start, Math.min(start + KEYS_PER_SEARCH, all.size()))))
                    // So many keys can be too long for a URL.
                    .usingStyle(SearchStyleEnum.POST)
                    .count(KEYS_PER_SEARCH)
                    .cacheControl(new CacheControlDirective().setNoCache(true))
                    .returnBundle(Bundle.class)
                    .execute();
            while (page != null) {
                resources(type, page).forEach(resource -> found.put(resource.getIdElement().getIdPart(), resource));
                page = page.getLink(IBaseBundle.LINK_NEXT) == null ? null : client.loadPage().next(page).execute();
            }
        }
        return List.copyOf(found.values());
    }

    private static <T extends Resource> Stream<T> resources(Class<T> type, Bundle results) {
        return results.getEntry().stream()
                .map(BundleEntryComponent::getResource)
                // The server may add an OperationOutcome with warnings.
                .filter(type::isInstance)
                .map(type::cast);
    }

    /**
     * Adds a new resource to what is written.
     *
     * @param location the segment of the message that it comes from, for a warning
     * @param match    closes the gap between our search and this write, in which somebody else may create it
     * @return a reference to the new resource, for others in the same transaction
     * @throws InvalidResourceException if the resource is not valid FHIR
     */
    Reference addCreate(PendingWrites writes, Resource resource, String location, String match) {
        validate(writes, resource, location);
        // The server replaces this temporary ID with the real one, also where other resources refer to it.
        String temporaryId = "urn:uuid:" + UUID.randomUUID();
        writes.transaction().addEntry().setFullUrl(temporaryId).setResource(resource).getRequest()
                .setMethod(HTTPVerb.POST)
                .setUrl(resource.fhirType())
                .setIfNoneExist(resource.fhirType() + "?" + match);
        return new Reference(temporaryId);
    }

    /**
     * Adds a changed resource to what is written. One that the message does not change is left alone, whatever it
     * claims, so that a repeated message never makes a new version.
     *
     * @param location as in {@link #addCreate}
     * @throws InvalidResourceException if the resource is not valid FHIR
     */
    void addUpdateIfChanged(PendingWrites writes, Resource before, Resource after, String location) {
        if (before.equalsDeep(after)) {
            return;
        }
        validate(writes, after, location);
        addUpdate(writes, after, before.getMeta().getVersionId());
    }

    /**
     * Takes back the claim of US Core if it is not true any more, for a resource that the server has changed by itself.
     * Writes nothing else, and nothing at all if there is no claim or if it is true.
     *
     * @param resource as it is on the server now
     * @param location as in {@link #addCreate}
     * @return what somebody should know
     */
    List<MessageIssue> takeBackFalseClaim(Resource resource, String location) {
        var writes = new PendingWrites();
        validator.removeFalseClaim(resource).ifPresent(places -> {
            writes.warn(profileNotMet(resource, location, places));
            addUpdate(writes, resource, resource.getMeta().getVersionId());
        });
        send(writes);
        return writes.warnings();
    }

    /** @param version refuses the update if the resource is no longer the version that we read */
    private static void addUpdate(PendingWrites writes, Resource resource, String version) {
        writes.transaction().addEntry().setResource(resource).getRequest()
                .setMethod(HTTPVerb.PUT)
                .setUrl(resource.fhirType() + "/" + resource.getIdElement().getIdPart())
                .setIfMatch("W/\"" + version + "\"");
    }

    private void validate(PendingWrites writes, Resource resource, String location) {
        validator.validate(resource)
                .ifPresent(places -> writes.warn(profileNotMet(resource, location, places)));
    }

    private static MessageIssue profileNotMet(Resource resource, String location, String places) {
        return MessageIssue.warning(PROFILE_NOT_MET, location,
                "The FHIR " + resource.fhirType() + " was written, but without the claim that it follows US Core, "
                        + "because it breaks a rule of that profile at " + places);
    }

    /** Writes everything or nothing. Does nothing if there is nothing to write. */
    void send(PendingWrites writes) {
        Bundle transaction = writes.transaction();
        if (!transaction.hasEntry()) {
            return;
        }
        Bundle response = client.transaction().withBundle(transaction).execute();
        for (int i = 0; i < transaction.getEntry().size(); i++) {
            boolean create = transaction.getEntry().get(i).getRequest().getMethod() == HTTPVerb.POST;
            if (create && !response.getEntry().get(i).getResponse().getStatus().startsWith("201")) {
                // The server found an existing resource and left it as it was, without our changes.
                throw new ResourceVersionConflictException("Created by somebody else in the meantime");
            }
        }
    }

    /** The search that finds a resource by its identifier, for use in {@link #addCreate}. */
    static String identifiedBy(AssignedIdentifier identifier) {
        String token = new TokenParam(identifier.system(), identifier.value()).getValueAsQueryToken();
        return "identifier=" + URLEncoder.encode(token, StandardCharsets.UTF_8);
    }

    /** Waits a random time, so that writers who collided do not collide again. */
    private static void pauseBeforeAttempt(int attempt) {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextLong(50L * attempt));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
