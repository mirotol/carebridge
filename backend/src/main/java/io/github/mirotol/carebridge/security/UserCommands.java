package io.github.mirotol.carebridge.security;

import java.io.PrintStream;
import java.nio.CharBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.BooleanSupplier;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionOperations;

import io.github.mirotol.carebridge.audit.AuditEvent;
import io.github.mirotol.carebridge.audit.AuditRecord;
import io.github.mirotol.carebridge.audit.AuditTrail;

/** What the user command does, apart from starting and reading its arguments. */
final class UserCommands {

    static final int DONE = 0;
    static final int FAILED = 1;
    static final int WRONG_USE = 2;

    static final String USAGE = """
            Usage: scripts/users.sh <command>

              create <user name> <OPERATOR|SUPERVISOR>   Create a user. Asks for the password.
              password <user name>                       Give a user a new password. Asks for it.
              disable <user name>                        Stop a user from logging in.
              enable <user name>                         Let a disabled user log in again.
              list                                       Show every user, without passwords.

            OPERATOR works with messages and sees no patient data. SUPERVISOR also sees original messages and patients.
            Add --password-stdin to read the password from one line of standard input instead, for scripts.
            """;

    private final UserAccounts accounts;
    private final AuditTrail audit;
    private final TransactionOperations transaction;
    private final PasswordEncoder encoder;
    private final PasswordPrompt prompt;
    private final PrintStream out;
    private final PrintStream err;

    /**
     * @param transaction keeps a change and its entry in the audit trail together: both are saved, or neither
     */
    UserCommands(UserAccounts accounts, AuditTrail audit, TransactionOperations transaction, PasswordEncoder encoder,
            PasswordPrompt prompt, PrintStream out, PrintStream err) {
        this.accounts = accounts;
        this.audit = audit;
        this.transaction = transaction;
        this.encoder = encoder;
        this.prompt = prompt;
        this.out = out;
        this.err = err;
    }

    /** @param arguments the arguments after "users", without options */
    int run(List<String> arguments) {
        if (arguments.isEmpty()) {
            return wrongUse();
        }
        String command = arguments.getFirst();
        List<String> rest = arguments.subList(1, arguments.size());
        return switch (command) {
            case "create" -> rest.size() == 2 ? create(rest.get(0), rest.get(1)) : wrongUse();
            case "password" -> rest.size() == 1 ? changePassword(rest.get(0)) : wrongUse();
            case "disable" -> rest.size() == 1 ? setEnabled(rest.get(0), false) : wrongUse();
            case "enable" -> rest.size() == 1 ? setEnabled(rest.get(0), true) : wrongUse();
            case "list" -> rest.isEmpty() ? list() : wrongUse();
            default -> wrongUse();
        };
    }

    private int create(String givenName, String givenRole) {
        String userName = UserNames.normalize(givenName);
        if (!UserNames.isAllowed(userName)) {
            return fail("A user name must have " + UserNames.RULE);
        }
        Role role;
        try {
            role = Role.valueOf(givenRole.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return fail("The role must be OPERATOR or SUPERVISOR");
        }
        Optional<String> hash = askForPassword(userName);
        if (hash.isEmpty()) {
            return FAILED;
        }
        Optional<Boolean> created = recorded(() -> accounts.create(userName, hash.get(), role),
                AuditRecord.userCreated(userName, role));
        if (created.isEmpty()) {
            return FAILED;
        }
        if (!created.get()) {
            return fail("There is already a user named " + userName + ". Use \"password\" to change their password");
        }
        out.println("Created " + userName + " with the role " + role + ".");
        return DONE;
    }

    private int changePassword(String givenName) {
        String userName = UserNames.normalize(givenName);
        if (accounts.findAll().stream().noneMatch(account -> account.userName().equals(userName))) {
            return fail("There is no user named " + userName);
        }
        Optional<String> hash = askForPassword(userName);
        if (hash.isEmpty()) {
            return FAILED;
        }
        Optional<Boolean> changed = recorded(() -> accounts.changePasswordHash(userName, hash.get()),
                AuditRecord.command(AuditEvent.USER_PASSWORD_CHANGED, userName));
        if (changed.isEmpty()) {
            return FAILED;
        }
        if (!changed.get()) {
            return fail("There is no user named " + userName);
        }
        out.println("Changed the password of " + userName + ". Sessions that are open stay open until they end.");
        return DONE;
    }

    private int setEnabled(String givenName, boolean enabled) {
        String userName = UserNames.normalize(givenName);
        Optional<Boolean> changed = recorded(() -> accounts.setEnabled(userName, enabled),
                AuditRecord.command(enabled ? AuditEvent.USER_ENABLED : AuditEvent.USER_DISABLED, userName));
        if (changed.isEmpty()) {
            return FAILED;
        }
        if (!changed.get()) {
            return fail("There is no user named " + userName);
        }
        out.println(enabled
                ? "Enabled " + userName + ". They can log in again."
                : "Disabled " + userName + ". They cannot log in any more. A session that is open stays open until "
                        + "it ends, at most after the time without activity in server.servlet.session.timeout.");
        return DONE;
    }

    private int list() {
        List<UserAccount> all = accounts.findAll();
        if (all.isEmpty()) {
            out.println("There are no users yet.");
        }
        for (UserAccount account : all) {
            out.printf("%-30s %-10s %-8s created %s%n", account.userName(), account.role(),
                    account.enabled() ? "enabled" : "disabled", account.createdAt());
        }
        return DONE;
    }

    /** @return the hash of a password that follows the rules, or nothing if there is none */
    private Optional<String> askForPassword(String userName) {
        char[] password = prompt.read("Password for " + userName + ": ");
        char[] repeated = null;
        try {
            if (password == null || password.length == 0) {
                fail("No password was given");
                return Optional.empty();
            }
            Optional<String> problem = Passwords.problem(password);
            if (problem.isPresent()) {
                fail(problem.get());
                return Optional.empty();
            }
            if (prompt.isInteractive()) {
                repeated = prompt.read("The same password again: ");
                if (repeated == null || !Arrays.equals(password, repeated)) {
                    fail("The two passwords are not the same");
                    return Optional.empty();
                }
            }
            return Optional.of(encoder.encode(CharBuffer.wrap(password)));
        } finally {
            // Shortens the time that the password stays in memory. Spring Security makes a copy as a String.
            if (password != null) {
                Arrays.fill(password, '\0');
            }
            if (repeated != null) {
                Arrays.fill(repeated, '\0');
            }
        }
    }

    /**
     * Makes a change and adds it to the audit trail, in one transaction.
     *
     * @param change true if it changed something, which is then recorded
     * @return whether it changed something, or nothing if it failed and nothing was saved
     */
    private Optional<Boolean> recorded(BooleanSupplier change, AuditRecord entry) {
        return CommandAudit.recorded(transaction, audit, change, entry, err);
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
