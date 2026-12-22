package io.github.mirotol.carebridge.fhir;

import java.io.IOException;
import java.io.UncheckedIOException;

import ca.uhn.fhir.rest.client.api.IHttpRequest;

/** Tells the requests of the FHIR client apart, for tests that step in before one of them. */
public final class FhirRequests {

    private FhirRequests() {
    }

    /**
     * Whether the request writes. Searches are POSTs as well: those for many identifiers go to {@code _search}, and
     * those for a name or a record number are a batch (see {@link SearchInBody}). Only a transaction and a merge
     * write.
     */
    public static boolean isWrite(IHttpRequest request) {
        if (request.getUri().contains("hapi.fhir.merge")) {
            return true;
        }
        if (!request.getHttpVerbName().equals("POST") || request.getUri().contains("_search")) {
            return false;
        }
        try {
            return request.getRequestBodyFromStream().contains("\"transaction\"");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
