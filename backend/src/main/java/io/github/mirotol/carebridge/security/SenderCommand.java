package io.github.mirotol.carebridge.security;

import java.io.PrintStream;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionOperations;

import io.github.mirotol.carebridge.audit.AuditEntries;
import org.springframework.core.env.Environment;

/**
 * Creates, lists and revokes sender tokens, from the command line: {@code java -jar carebridge.jar senders ...}, or
 * {@code scripts/senders.sh}. It uses the same database and settings as the application, which need not be running.
 */
public final class SenderCommand {

    /** The first argument that starts this command instead of the application. */
    public static final String NAME = "senders";

    /** Where the application finds its sources. Read as names only: this package knows nothing about HL7. */
    private static final String SOURCES = "carebridge.hl7.sources";

    /** Only the database and what it needs. Not a component, so that the application's own scan does not find it. */
    @EnableAutoConfiguration
    @Import({SenderTokens.class, AuditEntries.class})
    static class Context {
    }

    private SenderCommand() {
    }

    public static boolean isRequested(String[] args) {
        return args.length > 0 && args[0].equals(NAME);
    }

    /** @return the exit status */
    public static int run(String[] args) {
        return run(args, System.out, System.err);
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        List<String> all = Arrays.asList(args).subList(1, args.length);
        // Options such as --spring.datasource.url are for Spring Boot.
        List<String> arguments = all.stream().filter(argument -> !argument.startsWith("--")).toList();
        String[] springArguments = all.stream().filter(argument -> argument.startsWith("--")).toArray(String[]::new);
        try (ConfigurableApplicationContext context = CommandContexts.start(Context.class, springArguments)) {
            var commands = new SenderCommands(context.getBean(SenderTokens.class), context.getBean(AuditEntries.class),
                    context.getBean(TransactionOperations.class), configuredSources(context.getEnvironment()), out, err);
            return commands.run(arguments);
        }
    }

    /** The names of the sources in the settings, such as hospital-a, without what is configured for each. */
    static Set<String> configuredSources(Environment environment) {
        return Binder.get(environment)
                .bind(SOURCES, Bindable.mapOf(String.class, Object.class))
                .map(Map::keySet)
                .<Set<String>>map(Set::copyOf)
                .orElse(Set.of());
    }
}
