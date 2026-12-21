package io.github.mirotol.carebridge.security;

import java.nio.charset.StandardCharsets;
import java.security.DrbgParameters;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Makes sender tokens and turns them into what the database keeps.
 *
 * <p>A token is 256 random bits. It is stored only as its SHA-256 hash, and found again by that hash. A fast hash is
 * enough because nobody can guess 256 random bits, unlike a password that a person chose: NIST SP 800-63B-4 asks for
 * a slow password hash only for secrets shorter than 112 bits (section 3.1.2.2). Looking a token up by its hash also
 * means that no comparison of the token itself can leak, by its timing, how much of it was right.
 */
final class SenderTokenValues {

    /** Lets somebody, or a secret scanner, recognize a token that ended up somewhere it should not be. */
    static final String PREFIX = "cbs_";

    private static final int RANDOM_BYTES = 32;

    /** The prefix and 43 characters of base64url without padding, within the b64token syntax of RFC 6750. */
    private static final Pattern WELL_FORMED = Pattern.compile(Pattern.quote(PREFIX) + "[A-Za-z0-9_-]{43}");

    private static final SecureRandom RANDOM = newRandom();

    private SenderTokenValues() {
    }

    /**
     * A NIST SP 800-90A generator (Java's "DRBG") with a strength of 256 bits, rather than the platform's default,
     * which on Linux and macOS is not one of them.
     */
    private static SecureRandom newRandom() {
        try {
            return SecureRandom.getInstance("DRBG",
                    DrbgParameters.instantiation(256, DrbgParameters.Capability.PR_AND_RESEED, null));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Java has no DRBG with a strength of 256 bits", e);
        }
    }

    static String newToken() {
        byte[] bytes = new byte[RANDOM_BYTES];
        RANDOM.nextBytes(bytes);
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Nothing if the value cannot be a token, so that a malformed one costs no database query. */
    static Optional<byte[]> hash(String token) {
        if (!WELL_FORMED.matcher(token).matches()) {
            return Optional.empty();
        }
        try {
            return Optional.of(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Every Java has SHA-256", e);
        }
    }
}
