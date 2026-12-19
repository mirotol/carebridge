package io.github.mirotol.carebridge.fhir;

import ca.uhn.fhir.rest.client.api.IGenericClient;
import ca.uhn.fhir.rest.client.exceptions.FhirClientConnectionException;
import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;

/**
 * The FHIR server could not be reached, or it refused a request. The message is safe to log. The cause
 * is not, because it can quote the request, which contains patient data.
 */
public class FhirServerException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private FhirServerException(String message, Throwable cause) {
        super(message, cause);
    }

    static FhirServerException from(BaseServerResponseException e, IGenericClient client) {
        return new FhirServerException(e instanceof FhirClientConnectionException
                ? "Could not reach the FHIR server at " + client.getServerBase()
                : "The FHIR server answered with HTTP " + e.getStatusCode(), e);
    }
}
