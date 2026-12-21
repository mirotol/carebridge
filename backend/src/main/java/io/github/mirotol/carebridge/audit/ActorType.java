package io.github.mirotol.carebridge.audit;

/** Who did something. Stored by name. */
public enum ActorType {
    /** Somebody who logged in, or tried to, with their user name. */
    USER,
    /** A sending system, by the name of its token. Never the token. */
    SENDER,
    /** The user of the operating system who ran a command of the jar, such as scripts/users.sh. */
    COMMAND_LINE,
    /** Nobody CareBridge knows: a request without a valid token, or a login with a name that no user has. */
    UNKNOWN
}
