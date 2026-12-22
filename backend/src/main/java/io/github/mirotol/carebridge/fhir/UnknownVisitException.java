package io.github.mirotol.carebridge.fhir;

/**
 * Only the end or the status of a visit is to be written, but the visit is not on the FHIR server, although a newer
 * message has written it. Somebody has removed it since. Contains no patient data.
 */
public class UnknownVisitException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    UnknownVisitException() {
        super("The visit is not on the FHIR server");
    }
}
