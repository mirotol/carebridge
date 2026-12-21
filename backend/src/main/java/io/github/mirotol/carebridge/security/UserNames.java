package io.github.mirotol.carebridge.security;

import java.util.Locale;
import java.util.regex.Pattern;

/** The same rule as the constraint in migration V13, so that the command can explain a refusal. */
final class UserNames {

    private static final Pattern ALLOWED = Pattern.compile("[a-z0-9][a-z0-9._-]{0,62}");

    static final String RULE = "1 to 63 lower-case letters, digits, dots, hyphens or underscores, "
            + "beginning with a letter or digit";

    private UserNames() {
    }

    /** Lower case, so that a user who types their name with a capital letter is still found. */
    static String normalize(String userName) {
        return userName.strip().toLowerCase(Locale.ROOT);
    }

    static boolean isAllowed(String userName) {
        return ALLOWED.matcher(userName).matches();
    }
}
