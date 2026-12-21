package io.github.mirotol.carebridge.security;

import java.io.PrintStream;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** What the sender command does, apart from starting and reading its arguments. */
final class SenderCommands {

    static final int DONE = 0;
    static final int FAILED = 1;
    static final int WRONG_USE = 2;

    static final String USAGE = """
            Usage: scripts/senders.sh <command>

              create <name> <source>...   Create a token for a sending system, for one or more sources.
                                          Prints the token, once. CareBridge keeps only its hash.
              list                        Show every token by name and source, without the token itself.
              revoke <name>               Stop a token from working, at once.

            A source is a name under carebridge.hl7.sources, such as hospital-a. A message that names another
            source in MSH-3 and MSH-4 is refused. To change a token, create a second one for the same sources,
            give it to the sender, and then revoke the old one.
            """;

    private final SenderTokens tokens;
    private final Set<String> configuredSources;
    private final PrintStream out;
    private final PrintStream err;

    SenderCommands(SenderTokens tokens, Set<String> configuredSources, PrintStream out, PrintStream err) {
        this.tokens = tokens;
        this.configuredSources = configuredSources;
        this.out = out;
        this.err = err;
    }

    /** @param arguments the arguments after "senders", without options */
    int run(List<String> arguments) {
        if (arguments.isEmpty()) {
            return wrongUse();
        }
        String command = arguments.getFirst();
        List<String> rest = arguments.subList(1, arguments.size());
        return switch (command) {
            case "create" -> rest.size() >= 2 ? create(rest.getFirst(), rest.subList(1, rest.size())) : wrongUse();
            case "list" -> rest.isEmpty() ? list() : wrongUse();
            case "revoke" -> rest.size() == 1 ? revoke(rest.getFirst()) : wrongUse();
            default -> wrongUse();
        };
    }

    private int create(String givenName, List<String> givenSources) {
        String name = UserNames.normalize(givenName);
        if (!UserNames.isAllowed(name)) {
            return fail("A name must have " + UserNames.RULE);
        }
        Set<String> sources = new LinkedHashSet<>(givenSources);
        Set<String> unknown = new TreeSet<>(sources);
        unknown.removeAll(configuredSources);
        if (!unknown.isEmpty()) {
            return fail("Not a configured source: " + String.join(", ", unknown) + ". The sources are "
                    + (configuredSources.isEmpty() ? "none" : String.join(", ", new TreeSet<>(configuredSources))));
        }
        String token = SenderTokenValues.newToken();
        byte[] hash = SenderTokenValues.hash(token).orElseThrow();
        if (!tokens.create(name, hash, sources)) {
            return fail("There is already a token named " + name + ", perhaps revoked. Choose another name");
        }
        // The token alone on standard output, so that a script can take it; the rest for the person.
        err.println("Created the token " + name + " for " + String.join(", ", new TreeSet<>(sources)) + ".");
        err.println("This is the only time it is shown. Give it to the sender, who sends it as "
                + "\"Authorization: Bearer <token>\".");
        out.println(token);
        return DONE;
    }

    private int list() {
        List<SenderTokens.Listed> all = tokens.findAll();
        if (all.isEmpty()) {
            out.println("There are no sender tokens yet.");
        }
        for (SenderTokens.Listed token : all) {
            out.printf("%-30s %-30s created %s%s%n", token.name(), String.join(",", new TreeSet<>(token.sources())),
                    token.createdAt(), token.revokedAt() == null ? "" : ", revoked " + token.revokedAt());
        }
        return DONE;
    }

    private int revoke(String givenName) {
        String name = UserNames.normalize(givenName);
        return switch (tokens.revoke(name)) {
            case REVOKED -> {
                out.println("Revoked " + name + ". It stops working with the next request.");
                yield DONE;
            }
            case ALREADY_REVOKED -> {
                out.println(name + " was already revoked.");
                yield DONE;
            }
            case UNKNOWN -> fail("There is no token named " + name);
        };
    }

    private int wrongUse() {
        err.print(USAGE);
        return WRONG_USE;
    }

    private int fail(String reason) {
        err.println(reason + ".");
        return FAILED;
    }
}
