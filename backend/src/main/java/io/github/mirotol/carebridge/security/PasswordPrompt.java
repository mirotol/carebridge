package io.github.mirotol.carebridge.security;

import java.io.BufferedReader;
import java.io.Console;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/** Where the user command gets a password from. Never from an argument or an environment variable. */
interface PasswordPrompt {

    /** @return null if there is nothing more to read */
    char[] read(String prompt);

    /** Whether a person types the password, who can be asked to repeat it. */
    boolean isInteractive();

    /** The terminal, which does not show what is typed. */
    static PasswordPrompt terminal(Console console) {
        return new PasswordPrompt() {
            @Override
            public char[] read(String prompt) {
                return console.readPassword("%s", prompt);
            }

            @Override
            public boolean isInteractive() {
                return true;
            }
        };
    }

    /** One line of standard input for each password, for scripts and tests. The prompt is not shown. */
    static PasswordPrompt lines(InputStream input) {
        var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
        return new PasswordPrompt() {
            @Override
            public char[] read(String prompt) {
                try {
                    String line = reader.readLine();
                    return line == null ? null : line.toCharArray();
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }

            @Override
            public boolean isInteractive() {
                return false;
            }
        };
    }
}
