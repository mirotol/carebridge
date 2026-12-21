package io.github.mirotol.carebridge.security;

import java.io.Console;
import java.io.InputStream;
import java.io.PrintStream;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;

/**
 * Creates and changes users, from the command line: {@code java -jar carebridge.jar users ...}, or
 * {@code scripts/users.sh}. It uses the same database and settings as the application, which need not be running.
 *
 * <p>A password is never an argument or an environment variable, because those end up in the shell history and
 * can be read by other programs. The terminal asks for it without showing it. Scripts can pass it on standard input.
 */
public final class UserCommand {

    /** The first argument that starts this command instead of the application. */
    public static final String NAME = "users";

    private static final String PASSWORD_STDIN = "--password-stdin";

    /**
     * Only the database and what it needs. No web server, MLLP listener or retry worker. Not a component, so that
     * the application's own scan does not find it.
     */
    @EnableAutoConfiguration
    @Import(UserAccounts.class)
    static class Context {
    }

    private UserCommand() {
    }

    public static boolean isRequested(String[] args) {
        return args.length > 0 && args[0].equals(NAME);
    }

    /** @return the exit status */
    public static int run(String[] args) {
        return run(args, System.console(), System.in, System.out, System.err);
    }

    static int run(String[] args, Console console, InputStream input, PrintStream out, PrintStream err) {
        List<String> all = Arrays.asList(args).subList(1, args.length);
        // Options such as --spring.datasource.url are for Spring Boot.
        List<String> arguments = all.stream().filter(argument -> !argument.startsWith("--")).toList();
        boolean fromInput = all.contains(PASSWORD_STDIN);
        if (!fromInput && console == null) {
            err.println("There is no terminal to ask for a password. Add " + PASSWORD_STDIN
                    + " to read it from standard input.");
            return UserCommands.WRONG_USE;
        }
        PasswordPrompt prompt = fromInput ? PasswordPrompt.lines(input) : PasswordPrompt.terminal(console);
        String[] springArguments = all.stream()
                .filter(argument -> argument.startsWith("--") && !argument.equals(PASSWORD_STDIN))
                .toArray(String[]::new);
        try (ConfigurableApplicationContext context = start(springArguments)) {
            var commands = new UserCommands(context.getBean(UserAccounts.class), Passwords.encoder(), prompt, out, err);
            return commands.run(arguments);
        }
    }

    private static ConfigurableApplicationContext start(String[] springArguments) {
        var application = new SpringApplication(Context.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setBannerMode(Banner.Mode.OFF);
        application.setLogStartupInfo(false);
        // Only problems, so that the answer of the command is not lost among the messages of Spring Boot.
        application.setDefaultProperties(Map.of("logging.level.root", "warn"));
        return application.run(springArguments);
    }
}
