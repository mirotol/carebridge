package io.github.mirotol.carebridge.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PasswordsTest {

    @Test
    void hashesWithBcryptAndSaysSoInTheHash() {
        String hash = Passwords.encoder().encode("correct horse battery staple");

        assertThat(hash).startsWith("{bcrypt}$2a$10$");
        assertThat(Passwords.encoder().matches("correct horse battery staple", hash)).isTrue();
        // A new salt each time, so that two users with the same password do not have the same hash.
        assertThat(Passwords.encoder().encode("correct horse battery staple")).isNotEqualTo(hash);
    }

    @Test
    void countsCharactersNotBytes() {
        // 15 characters, 30 bytes in UTF-8.
        assertThat(Passwords.problem("äääääääääääääää".toCharArray())).isEmpty();
        assertThat(Passwords.problem("ääääääääääääää".toCharArray())).isPresent();
    }

    @Test
    void acceptsAtMost72Bytes() {
        assertThat(Passwords.problem("a".repeat(72).toCharArray())).isEmpty();
        assertThat(Passwords.problem("a".repeat(73).toCharArray())).isPresent();
    }

    @Test
    void doesNotAskForDigitsOrCapitals() {
        assertThat(Passwords.problem("only small words here".toCharArray())).isEmpty();
    }
}
