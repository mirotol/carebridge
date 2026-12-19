package io.github.mirotol.carebridge.fhir;

/** The FHIR server could not be reached, or it refused a request. */
public class FhirServerException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    FhirServerException(String message, Throwable cause) {
        super(message, cause);
    }
}
