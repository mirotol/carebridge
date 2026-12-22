package io.github.mirotol.carebridge.fhir;

import ca.uhn.fhir.rest.client.exceptions.FhirClientConnectionException;
import ca.uhn.fhir.rest.server.exceptions.BaseServerResponseException;

/**
 * The FHIR server gave no usable answer, or it refused a request. The message is safe to log and to
 * show. The cause is not, because it can quote the request, which contains patient data.
 */
public class FhirServerException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final boolean temporary;

    private FhirServerException(String message, boolean temporary, Throwable cause) {
        super(message, cause);
        this.temporary = temporary;
    }

    static FhirServerException from(BaseServerResponseException e) {
        // Also covers a lost connection, a timeout and an answer that was cut short. In all of them the
        // server may have done what we asked.
        if (e instanceof FhirClientConnectionException) {
            return new FhirServerException(
                    "No usable answer from the FHIR server (" + rootCause(e).getClass().getSimpleName() + ")", true, e);
        }
        return new FhirServerException(
                "The FHIR server answered with HTTP " + e.getStatusCode(), isTemporary(e.getStatusCode()), e);
    }

    /**
     * One entry of a batch failed, although the batch as a whole was answered.
     *
     * @param status the status of the entry, or null if the answer had none that could be read
     */
    static FhirServerException answered(Integer status) {
        if (status == null) {
            return new FhirServerException("No usable answer from the FHIR server (a batch without a result)", true,
                    null);
        }
        return new FhirServerException("The FHIR server answered with HTTP " + status, isTemporary(status), null);
    }

    /**
     * The server cannot do what we want, and will not be able to as long as nobody changes something.
     *
     * @param reason must not contain patient data
     */
    static FhirServerException refused(String reason, Throwable cause) {
        return new FhirServerException(reason, false, cause);
    }

    /** Whether the same request may succeed later, without anybody changing anything. */
    public boolean isTemporary() {
        return temporary;
    }

    /** Only a clear refusal is permanent. Retrying in vain costs less than giving up on a message. */
    private static boolean isTemporary(int status) {
        return switch (status) {
            // The server was too slow, too busy, or somebody else kept changing the same resource.
            case 408, 429, 409, 412 -> true;
            // The server cannot do this at all.
            case 501 -> false;
            default -> status < 400 || status >= 500;
        };
    }

    private static Throwable rootCause(Throwable e) {
        Throwable cause = e;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }
}
