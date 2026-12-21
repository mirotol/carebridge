package io.github.mirotol.carebridge.security;

/**
 * Who is logged in, for the operator UI.
 *
 * @param idleTimeoutSeconds how long the session lasts without a request. The UI logs out after the same time
 *                           without any input, because its own polling would keep the session alive forever.
 */
record CurrentUser(String userName, Role role, long idleTimeoutSeconds) {
}
