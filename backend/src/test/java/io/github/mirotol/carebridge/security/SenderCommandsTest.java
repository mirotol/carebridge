package io.github.mirotol.carebridge.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionOperations;

import io.github.mirotol.carebridge.audit.ActorType;
import io.github.mirotol.carebridge.audit.AuditEvent;
import io.github.mirotol.carebridge.audit.AuditRecord;
import io.github.mirotol.carebridge.audit.TestAuditTrail;
import org.springframework.mock.env.MockEnvironment;

class SenderCommandsTest {

    private static final Set<String> SOURCES = Set.of("hospital-a", "hospital-a-lab");

    private final TestSenderTokens.InMemory tokens = new TestSenderTokens.InMemory();
    private final TestAuditTrail.InMemory audit = new TestAuditTrail.InMemory();
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    private int run(String... arguments) {
        out.reset();
        err.reset();
        var commands = new SenderCommands(tokens, audit, TransactionOperations.withoutTransaction(), SOURCES,
                new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8));
        return commands.run(List.of(arguments));
    }

    private String out() {
        return out.toString(StandardCharsets.UTF_8);
    }

    private String err() {
        return err.toString(StandardCharsets.UTF_8);
    }

    @Test
    void printsANewTokenAloneOnStandardOutputAndKeepsOnlyItsHash() {
        assertThat(run("create", "Hospital-A-Engine", "hospital-a", "hospital-a-lab")).isEqualTo(SenderCommands.DONE);

        String token = out().strip();
        assertThat(token).matches("cbs_[A-Za-z0-9_-]{43}");
        assertThat(out()).isEqualTo(token + System.lineSeparator());
        assertThat(err()).contains("Created the token hospital-a-engine for hospital-a, hospital-a-lab")
                .contains("only time it is shown")
                .doesNotContain(token);
        assertThat(tokens.findSender(SenderTokenValues.hash(token).orElseThrow()))
                .contains(new Sender("hospital-a-engine", SOURCES));
    }

    @Test
    void makesADifferentTokenEachTime() {
        run("create", "first", "hospital-a");
        String first = out().strip();
        run("create", "second", "hospital-a");

        assertThat(out().strip()).isNotEqualTo(first);
    }

    @Test
    void refusesASourceThatIsNotConfigured() {
        assertThat(run("create", "engine", "hospital-a", "hospital-b")).isEqualTo(SenderCommands.FAILED);

        assertThat(err()).contains("Not a configured source: hospital-b. The sources are hospital-a, hospital-a-lab");
        assertThat(out()).isEmpty();
        assertThat(tokens.findAll()).isEmpty();
    }

    @Test
    void neverGivesTheNameOfATokenAgainEvenWhenRevoked() {
        run("create", "engine", "hospital-a");
        run("revoke", "engine");

        assertThat(run("create", "engine", "hospital-a")).isEqualTo(SenderCommands.FAILED);
        assertThat(err()).contains("There is already a token named engine, perhaps revoked");
        assertThat(out()).isEmpty();
    }

    @Test
    void refusesANameThatBreaksTheRule() {
        assertThat(run("create", "has space", "hospital-a")).isEqualTo(SenderCommands.FAILED);
        assertThat(err()).contains("A name must have 1 to 63 lower-case letters");
    }

    @Test
    void revokesAToken() {
        run("create", "engine", "hospital-a");
        String token = out().strip();

        assertThat(run("revoke", "engine")).isEqualTo(SenderCommands.DONE);
        assertThat(out()).contains("Revoked engine. It stops working with the next request.");
        assertThat(tokens.findSender(SenderTokenValues.hash(token).orElseThrow())).isEmpty();

        assertThat(run("revoke", "engine")).isEqualTo(SenderCommands.DONE);
        assertThat(out()).contains("engine was already revoked.");
        assertThat(run("revoke", "nobody")).isEqualTo(SenderCommands.FAILED);
        assertThat(err()).contains("There is no token named nobody.");
        // Revoking it again changed nothing, so it is not recorded again.
        assertThat(audit.recorded()).extracting(AuditRecord::event, AuditRecord::subject).containsExactly(
                tuple(AuditEvent.SENDER_TOKEN_CREATED, "engine"), tuple(AuditEvent.SENDER_TOKEN_REVOKED, "engine"));
        assertThat(audit.recorded().toString()).doesNotContain(token);
    }

    @Test
    void recordsWhoCreatedATokenForWhichSources() {
        run("create", "engine", "hospital-a-lab", "hospital-a");

        assertThat(audit.recorded()).singleElement().satisfies(entry -> {
            assertThat(entry.actor().type()).isEqualTo(ActorType.COMMAND_LINE);
            assertThat(entry.detail()).isEqualTo("for hospital-a, hospital-a-lab");
        });
    }

    @Test
    void printsNoTokenWhenItsCreationCannotBeRecorded() {
        audit.breakIt();

        assertThat(run("create", "engine", "hospital-a")).isEqualTo(SenderCommands.FAILED);
        assertThat(out()).isEmpty();
        assertThat(err()).contains("Nothing was changed");
    }

    @Test
    void listsTokensWithoutThem() {
        run("create", "engine", "hospital-a-lab", "hospital-a");
        String token = out().strip();
        run("create", "old-engine", "hospital-a");
        run("revoke", "old-engine");

        assertThat(run("list")).isEqualTo(SenderCommands.DONE);

        assertThat(out()).contains("engine", "hospital-a,hospital-a-lab", "old-engine", "revoked")
                .doesNotContain(token, "cbs_");
    }

    @Test
    void explainsHowToUseIt() {
        assertThat(run()).isEqualTo(SenderCommands.WRONG_USE);
        assertThat(run("create", "engine")).isEqualTo(SenderCommands.WRONG_USE);
        assertThat(run("revoke")).isEqualTo(SenderCommands.WRONG_USE);
        assertThat(err()).contains("Usage: scripts/senders.sh");
    }

    @Test
    void readsTheNamesOfTheConfiguredSources() {
        var environment = new MockEnvironment()
                .withProperty("carebridge.hl7.sources.hospital-a.sending-application", "ADT1")
                .withProperty("carebridge.hl7.sources.hospital-a.mrn-systems.[HOSP_A]", "https://example/mrn")
                .withProperty("carebridge.hl7.sources.hospital-a-lab.sending-application", "LAB1");

        assertThat(SenderCommand.configuredSources(environment)).containsExactlyInAnyOrder("hospital-a", "hospital-a-lab");
        assertThat(SenderCommand.configuredSources(new MockEnvironment())).isEmpty();
    }
}
