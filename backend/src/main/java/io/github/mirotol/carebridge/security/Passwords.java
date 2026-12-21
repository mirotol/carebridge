package io.github.mirotol.carebridge.security;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * How passwords are hashed and which ones are accepted.
 *
 * <p>NIST SP 800-63B-4, section 3.1.1.2, asks for at least 15 characters when a password is the only factor, and
 * forbids rules about mixing kinds of characters. Bcrypt reads at most 72 bytes, and Spring Security refuses a longer
 * password rather than ignore the rest.
 */
final class Passwords {

    static final int MIN_CHARACTERS = 15;
    static final int MAX_BYTES = 72;

    private Passwords() {
    }

    /**
     * Bcrypt, as the Javadoc of {@link PasswordEncoderFactories} says. Each hash names its algorithm in front, such
     * as {@code {bcrypt}}, so that a later version can choose another one without making old hashes useless.
     */
    static PasswordEncoder encoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    /** Why the password cannot be used, if it cannot. */
    static Optional<String> problem(char[] password) {
        String text = new String(password);
        if (text.codePointCount(0, text.length()) < MIN_CHARACTERS) {
            return Optional.of("The password must have at least " + MIN_CHARACTERS + " characters");
        }
        if (text.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            return Optional.of("The password must not be longer than " + MAX_BYTES
                    + " bytes in UTF-8. That is 72 characters without accents, and fewer with them");
        }
        return Optional.empty();
    }
}
