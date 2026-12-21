package io.github.mirotol.carebridge.audit;

/**
 * An entry could not be added to the audit trail. Whatever needed it must not happen, or must show nothing. The
 * message names only the kind of failure: the message of a database error can quote the values.
 */
public class AuditUnavailableException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public AuditUnavailableException(Throwable cause) {
        super("Could not add an entry to the audit trail (" + cause.getClass().getSimpleName() + ")", cause);
    }
}
