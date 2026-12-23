package io.github.mirotol.carebridge.messaging;

/**
 * How many messages arrived in some time, by what has become of them until now. Each message counts once.
 *
 * @param succeeded  written to the FHIR server
 * @param rejected   unusable as they are
 * @param failed     given up
 * @param repeated   the same as an earlier one, which is the one that counts
 * @param unfinished not read yet, waiting for an earlier one, or to be tried again
 */
public record MessageCounts(int succeeded, int rejected, int failed, int repeated, int unfinished) {

    public static final MessageCounts NONE = new MessageCounts(0, 0, 0, 0, 0);
}
