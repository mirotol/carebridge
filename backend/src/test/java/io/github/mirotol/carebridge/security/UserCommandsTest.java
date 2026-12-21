package io.github.mirotol.carebridge.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionOperations;

import io.github.mirotol.carebridge.audit.ActorType;
import io.github.mirotol.carebridge.audit.AuditEvent;
import io.github.mirotol.carebridge.audit.AuditRecord;
import io.github.mirotol.carebridge.audit.TestAuditTrail;

class UserCommandsTest {

    private static final String PASSWORD = "correct horse battery staple";

    private final UserAccounts accounts = mock(UserAccounts.class);
    private final TestAuditTrail.InMemory audit = new TestAuditTrail.InMemory();
    private final PasswordEncoder encoder = Passwords.encoder();
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    /** A person at a terminal who types these answers, one for each question. */
    private static PasswordPrompt typing(String... answers) {
        Deque<String> left = new ArrayDeque<>(List.of(answers));
        return new PasswordPrompt() {
            @Override
            public char[] read(String prompt) {
                return left.isEmpty() ? null : left.removeFirst().toCharArray();
            }

            @Override
            public boolean isInteractive() {
                return true;
            }
        };
    }

    private int run(PasswordPrompt prompt, String... arguments) {
        var commands = new UserCommands(accounts, audit, TransactionOperations.withoutTransaction(), encoder, prompt,
                new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8));
        return commands.run(List.of(arguments));
    }

    private String output() {
        return out.toString(StandardCharsets.UTF_8) + err.toString(StandardCharsets.UTF_8);
    }

    @Test
    void createsAUserWithAHashOfThePassword() {
        when(accounts.create(anyString(), anyString(), any())).thenReturn(true);

        int status = run(typing(PASSWORD, PASSWORD), "create", "Ada", "supervisor");

        assertThat(status).isZero();
        verify(accounts).create(eq("ada"), argThat(hash -> hash.startsWith("{bcrypt}$2a$10$")
                && encoder.matches(PASSWORD, hash)), eq(Role.SUPERVISOR));
        assertThat(output()).contains("Created ada with the role SUPERVISOR").doesNotContain(PASSWORD);
        assertThat(audit.recorded()).singleElement().satisfies(entry -> {
            assertThat(entry.event()).isEqualTo(AuditEvent.USER_CREATED);
            assertThat(entry.actor().type()).isEqualTo(ActorType.COMMAND_LINE);
            assertThat(entry.actor().name()).isEqualTo(System.getProperty("user.name"));
            assertThat(entry.subject()).isEqualTo("ada");
            assertThat(entry.detail()).isEqualTo("role SUPERVISOR");
            assertThat(entry.toString()).doesNotContain(PASSWORD, "bcrypt");
        });
    }

    /** With the real database, the change is undone as well: see AuditTrailIntegrationTest. */
    @Test
    void failsWhenTheChangeCannotBeRecorded() {
        when(accounts.create(anyString(), anyString(), any())).thenReturn(true);
        audit.breakIt();

        assertThat(run(typing(PASSWORD, PASSWORD), "create", "ada", "OPERATOR")).isEqualTo(UserCommands.FAILED);
        assertThat(output()).contains("Nothing was changed").doesNotContain("Created ada");
    }

    @Test
    void refusesTwoDifferentPasswords() {
        int status = run(typing(PASSWORD, PASSWORD + "!"), "create", "ada", "OPERATOR");

        assertThat(status).isEqualTo(UserCommands.FAILED);
        assertThat(output()).contains("The two passwords are not the same");
        verify(accounts, never()).create(anyString(), anyString(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "fourteen chars", "ääääääääääääääääääääääääääääääääääääää"})
    void refusesAPasswordThatBreaksTheRules(String password) {
        int status = run(typing(password, password), "create", "ada", "OPERATOR");

        assertThat(status).isEqualTo(UserCommands.FAILED);
        verify(accounts, never()).create(anyString(), anyString(), any());
    }

    @Test
    void acceptsAPasswordOfExactlyTheShortestLength() {
        when(accounts.create(anyString(), anyString(), any())).thenReturn(true);

        assertThat(run(typing("fifteen chars!!", "fifteen chars!!"), "create", "ada", "OPERATOR")).isZero();
    }

    @Test
    void asksOnlyOnceWhenAScriptGivesThePassword() {
        when(accounts.create(anyString(), anyString(), any())).thenReturn(true);
        var input = new ByteArrayInputStream((PASSWORD + "\n").getBytes(StandardCharsets.UTF_8));

        assertThat(run(PasswordPrompt.lines(input), "create", "ada", "OPERATOR")).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"-ada", "ada smith", "ada@example", "ådå"})
    void refusesAUserNameThatBreaksTheRules(String userName) {
        int status = run(typing(PASSWORD, PASSWORD), "create", userName, "OPERATOR");

        assertThat(status).isEqualTo(UserCommands.FAILED);
        assertThat(output()).contains("A user name must have");
    }

    @Test
    void refusesAnUnknownRole() {
        assertThat(run(typing(PASSWORD, PASSWORD), "create", "ada", "ADMIN")).isEqualTo(UserCommands.FAILED);
        assertThat(output()).contains("The role must be OPERATOR or SUPERVISOR");
    }

    @Test
    void doesNotReplaceAUserWhoExists() {
        when(accounts.create(anyString(), anyString(), any())).thenReturn(false);

        assertThat(run(typing(PASSWORD, PASSWORD), "create", "ada", "OPERATOR")).isEqualTo(UserCommands.FAILED);
        assertThat(output()).contains("There is already a user named ada");
        assertThat(audit.recorded()).isEmpty();
    }

    @Test
    void changesAPassword() {
        when(accounts.findAll()).thenReturn(List.of(new UserAccount("ada", Role.OPERATOR, true, Instant.EPOCH)));
        when(accounts.changePasswordHash(anyString(), anyString())).thenReturn(true);

        assertThat(run(typing(PASSWORD, PASSWORD), "password", "ada")).isZero();
        verify(accounts).changePasswordHash(eq("ada"), argThat(hash -> encoder.matches(PASSWORD, hash)));
        assertThat(audit.recorded()).singleElement().satisfies(entry -> {
            assertThat(entry.event()).isEqualTo(AuditEvent.USER_PASSWORD_CHANGED);
            assertThat(entry.subject()).isEqualTo("ada");
            assertThat(entry.toString()).doesNotContain(PASSWORD, "bcrypt");
        });
    }

    @Test
    void doesNotAskForAPasswordOfSomebodyWhoDoesNotExist() {
        assertThat(run(typing(), "password", "nobody")).isEqualTo(UserCommands.FAILED);
        assertThat(output()).contains("There is no user named nobody");
    }

    @Test
    void disablesAndEnablesAUser() {
        when(accounts.setEnabled(anyString(), anyBoolean())).thenReturn(true);

        assertThat(run(typing(), "disable", "ada")).isZero();
        assertThat(run(typing(), "enable", "ada")).isZero();
        verify(accounts).setEnabled("ada", false);
        verify(accounts).setEnabled("ada", true);
        assertThat(audit.recorded()).extracting(AuditRecord::event, AuditRecord::subject).containsExactly(
                tuple(AuditEvent.USER_DISABLED, "ada"), tuple(AuditEvent.USER_ENABLED, "ada"));
    }

    @Test
    void listsUsersWithoutTheirHashes() {
        when(accounts.findAll()).thenReturn(List.of(new UserAccount("ada", Role.SUPERVISOR, false, Instant.EPOCH)));

        assertThat(run(typing(), "list")).isZero();
        assertThat(output()).contains("ada").contains("SUPERVISOR").contains("disabled").doesNotContain("bcrypt");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "create", "create ada", "delete ada", "list everything"})
    void explainsHowToUseIt(String arguments) {
        int status = run(typing(), arguments.isEmpty() ? new String[0] : arguments.split(" "));

        assertThat(status).isEqualTo(UserCommands.WRONG_USE);
        assertThat(output()).contains("Usage:");
    }

    @Test
    void refusesToReadAPasswordWithoutATerminalUnlessTold() {
        var errors = new ByteArrayOutputStream();

        int status = UserCommand.run(new String[] {"users", "create", "ada", "OPERATOR"}, null,
                new ByteArrayInputStream(new byte[0]), System.out, new PrintStream(errors, true, StandardCharsets.UTF_8));

        assertThat(status).isEqualTo(UserCommands.WRONG_USE);
        assertThat(errors.toString(StandardCharsets.UTF_8)).contains("--password-stdin");
    }
}
