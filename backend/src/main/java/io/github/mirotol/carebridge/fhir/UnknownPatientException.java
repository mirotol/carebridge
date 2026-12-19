package io.github.mirotol.carebridge.fhir;

/**
 * Nobody on the FHIR server has the record number of the message, so there is no record to write to. The
 * message itself may be fine: the admission may still be on its way. Contains no patient data.
 */
public class UnknownPatientException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    UnknownPatientException() {
        super("The patient is not on the FHIR server");
    }
}
