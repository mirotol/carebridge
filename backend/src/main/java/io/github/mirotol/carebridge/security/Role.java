package io.github.mirotol.carebridge.security;

/** What a user may do. Each user has exactly one role. */
public enum Role {
    /** Works with messages: lists them, reads their problems and attempts, and retries them. Sees no patient data. */
    OPERATOR,
    /** Everything an operator does, and also original messages and patients. */
    SUPERVISOR
}
