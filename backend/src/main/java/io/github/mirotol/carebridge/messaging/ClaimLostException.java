package io.github.mirotol.carebridge.messaging;

/** An attempt took so long that a newer one has replaced it. Its result must not be recorded. */
public class ClaimLostException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    ClaimLostException(Claim claim) {
        super("Attempt " + claim.attempt() + " of message " + claim.messageId() + " has been replaced");
    }
}
