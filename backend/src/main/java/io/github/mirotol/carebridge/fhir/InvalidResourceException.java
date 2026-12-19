package io.github.mirotol.carebridge.fhir;

/** CareBridge was about to write a resource that breaks the rules of FHIR. The message has no patient data. */
public class InvalidResourceException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    InvalidResourceException(String message) {
        super(message);
    }
}
