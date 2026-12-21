package io.github.mirotol.carebridge.audit;

/**
 * Who did something.
 *
 * @param name the user name, the name of the sender token or of the operating system's user, or null if unknown
 */
public record Actor(ActorType type, String name) {

    public Actor {
        if (type == null || (type == ActorType.UNKNOWN) != (name == null)) {
            throw new IllegalArgumentException("Only an unknown actor has no name");
        }
    }

    public static Actor user(String userName) {
        return new Actor(ActorType.USER, userName);
    }

    public static Actor sender(String tokenName) {
        return new Actor(ActorType.SENDER, tokenName);
    }

    /** As Java reports the user who runs it. On a shared account, that does not say which person it was. */
    public static Actor commandLine() {
        String name = System.getProperty("user.name");
        return new Actor(ActorType.COMMAND_LINE, name == null || name.isBlank() ? "(unknown)" : name);
    }

    public static Actor unknown() {
        return new Actor(ActorType.UNKNOWN, null);
    }
}
