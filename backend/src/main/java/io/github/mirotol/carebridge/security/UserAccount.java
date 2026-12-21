package io.github.mirotol.carebridge.security;

import java.time.Instant;

/** A user as the command lists them. Without the password hash, which nothing needs to show. */
public record UserAccount(String userName, Role role, boolean enabled, Instant createdAt) {
}
