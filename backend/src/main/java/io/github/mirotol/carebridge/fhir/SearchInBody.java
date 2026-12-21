package io.github.mirotol.carebridge.fhir;

import static java.util.stream.Collectors.joining;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Bundle.BundleEntryComponent;
import org.hl7.fhir.r4.model.Bundle.BundleType;
import org.hl7.fhir.r4.model.Bundle.HTTPVerb;
import org.hl7.fhir.r4.model.Resource;

import ca.uhn.fhir.rest.api.CacheControlDirective;
import ca.uhn.fhir.rest.api.Constants;
import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.gclient.ICriterion;
import ca.uhn.fhir.rest.gclient.ICriterionInternal;
import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;

/**
 * A search whose parameters are patient data, such as a family name or a medical record number, sent in the body of
 * a request instead of in its address.
 *
 * <p>The FHIR server that CareBridge uses writes the parameters of every search to its log, whether the search comes
 * as {@code GET [type]?...} or as {@code POST [type]/_search} with a form: we tried both. It does not do so for the
 * entries of a batch (https://hl7.org/fhir/R4/http.html#transaction), which this sends: a Bundle with one entry that
 * is the search. A proxy in front of the server would not see the parameters either, because they are not in the
 * address. {@code FhirServerLogIntegrationTest} shows it with the real server.
 *
 * <p>Only for the first page: the address of a next page is the server's own, without the parameters.
 */
final class SearchInBody {

    /** "200 OK", or a status that the server did not explain. */
    private static final Pattern STATUS = Pattern.compile("^(\\d{3})\\b");

    private SearchInBody() {
    }

    /**
     * @param type      such as Patient
     * @param criterion as for a search with the client, which also escapes the value as it would in an address
     * @param count     the most results on the page
     * @return the result of the search, as a {@code searchset} Bundle
     * @throws FhirServerException if the server gives no usable answer or refuses the search
     */
    static Bundle execute(IGenericClient client, Class<? extends Resource> type, ICriterion<?> criterion, int count) {
        var parameter = (ICriterionInternal) criterion;
        var parameters = new LinkedHashMap<String, String>();
        parameters.put(parameter.getParameterName(), parameter.getParameterValue(client.getFhirContext()));
        parameters.put(Constants.PARAM_COUNT, Integer.toString(count));
        var batch = new Bundle().setType(BundleType.BATCH);
        batch.addEntry().getRequest()
                .setMethod(HTTPVerb.GET)
                .setUrl(client.getFhirContext().getResourceType(type) + "?" + parameters.entrySet().stream()
                        .map(entry -> entry.getKey() + "=" + encode(entry.getValue()))
                        .collect(joining("&")));
        Bundle answer;
        try {
            answer = client.transaction().withBundle(batch)
                    // HAPI may otherwise repeat the result of the same search from up to a minute ago. The server
                    // applies the header of a batch to its entries as well; FhirServerLogIntegrationTest shows it.
                    .cacheControl(new CacheControlDirective().setNoCache(true))
                    .execute();
        } catch (BaseServerResponseException e) {
            throw FhirServerException.from(e);
        }
        BundleEntryComponent entry = answer.getEntry().size() == 1 ? answer.getEntryFirstRep() : null;
        if (entry != null && entry.getResource() instanceof Bundle results) {
            return results;
        }
        // The search itself failed. The server says why in the entry, and the status counts as for a search alone.
        throw FhirServerException.answered(entry == null ? null : status(entry.getResponse().getStatus()));
    }

    /** Like URLEncoder, but a space is %20: the server reads the address of an entry as an address, not a form. */
    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static Integer status(String text) {
        Matcher matcher = STATUS.matcher(text == null ? "" : text);
        return matcher.find() ? Integer.valueOf(matcher.group(1)) : null;
    }
}
