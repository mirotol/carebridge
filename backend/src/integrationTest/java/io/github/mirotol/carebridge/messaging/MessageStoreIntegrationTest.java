package io.github.mirotol.carebridge.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

import io.github.mirotol.carebridge.ComposeFile;
import io.github.mirotol.carebridge.messaging.MessageIssue.Code;
import tools.jackson.databind.json.JsonMapper;

/**
 * Which newer messages stop an older one from being used, with a real database. Each test has a patient of
 * its own.
 */
class MessageStoreIntegrationTest {

    private static final Duration LEASE = Duration.ofMinutes(5);
    private static final String ADMISSION = "admission";
    private static final String ORDER_1 = "order https://a.example/order|1";
    private static final String ORDER_2 = "order https://a.example/order|2";
    private static final String ORDER_3 = "order https://a.example/order|3";

    private static final PostgreSQLContainer DATABASE = new PostgreSQLContainer(ComposeFile.image("app-db"));

    private static JdbcClient jdbc;
    private static MessageStore messages;
    /** Read and given up before the store recorded what a message writes. */
    private static UUID oldAdmission;

    @BeforeAll
    static void start() {
        DATABASE.start();
        var dataSource = new DriverManagerDataSource(
                DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
        jdbc = JdbcClient.create(dataSource);
        messages = new MessageStore(jdbc, JsonMapper.builder().build(),
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)));

        Flyway.configure().dataSource(dataSource).target("8").load().migrate();
        oldAdmission = jdbc.sql("""
                        insert into inbound_message (payload, status, patient_key, patient_order)
                        values ('x', 'FAILED', 'migrated', nextval('inbound_message_patient_order'))
                        returning id
                        """)
                .query(UUID.class).single();
        jdbc.sql("insert into inbound_message (payload, status) values ('x', 'REJECTED')").update();
        Flyway.configure().dataSource(dataSource).target("9").load().migrate();
        // The source tells the rows apart.
        jdbc.sql("""
                        insert into inbound_message (payload, status, source, patient_key, patient_order, writes) values
                            ('x', 'SUCCEEDED', 'old admission', null, null, null),
                            ('x', 'FAILED', 'admission', 'old', 1, array['admission']),
                            ('x', 'FAILED', 'lab results', 'old', 2, array['order https://a.example/order|1']),
                            ('x', 'REJECTED', 'rejected', null, null, null),
                            ('x', 'FAILED', 'not read', null, null, null)
                        """).update();
        jdbc.sql("""
                        insert into inbound_message (payload, status, source, duplicate_of)
                        select 'x', 'DUPLICATE', 'duplicate of ' || source, id from inbound_message
                        where source in ('lab results', 'rejected')
                        """).update();
        Flyway.configure().dataSource(dataSource).load().migrate();
    }

    @AfterAll
    static void stop() {
        DATABASE.stop();
    }

    @Test
    void treatsMessagesFromBeforeTheMigrationAsAdmissions() {
        succeed("migrated", ORDER_1);
        fail(restart(oldAdmission).orElseThrow());

        succeed("migrated", ADMISSION);
        assertRestartRefused(oldAdmission);
    }

    @Test
    void recordsTheTypeOfOlderMessagesOnlyWhereItIsCertain() {
        var types = new HashMap<String, String>();
        jdbc.sql("select source, type from inbound_message where source is not null and source not like 'https:%'")
                .query(row -> {
                    types.put(row.getString("source"), row.getString("type"));
                });

        assertThat(types).containsEntry("old admission", "ADMISSION")
                .containsEntry("admission", "ADMISSION")
                .containsEntry("lab results", "LAB_RESULTS")
                .containsEntry("duplicate of lab results", "LAB_RESULTS")
                .containsEntry("rejected", null)
                .containsEntry("not read", null)
                .containsEntry("duplicate of rejected", null);
    }

    @Test
    void refusesToRestartAnAdmissionAfterANewerOne() {
        UUID failed = fail("admissions", ADMISSION);
        succeed("admissions", ADMISSION);

        assertRestartRefused(failed);
    }

    @Test
    void restartsAnAdmissionAfterANewerResult() {
        UUID failed = fail("admission-result", ADMISSION);
        succeed("admission-result", ORDER_1);

        assertThat(restart(failed)).isPresent();
    }

    @Test
    void restartsAResultAfterANewerAdmission() {
        UUID failed = fail("result-admission", ORDER_1);
        succeed("result-admission", ADMISSION);

        assertThat(restart(failed)).isPresent();
    }

    @Test
    void refusesToRestartAResultAfterANewerOneForTheSameOrder() {
        UUID failed = fail("same-order", ORDER_1);
        succeed("same-order", ORDER_1);

        assertRestartRefused(failed);
    }

    @Test
    void refusesToRestartAResultWhileANewerOneForTheSameOrderIsBeingWritten() {
        UUID failed = fail("busy-order", ORDER_1);
        Claim running = read("busy-order", ORDER_1);

        assertRestartRefused(failed);
        fail(running);
        assertThat(restart(failed)).isPresent();
    }

    @Test
    void restartsAResultAfterANewerOneForAnotherOrder() {
        UUID failed = fail("other-order", ORDER_1);
        succeed("other-order", ORDER_2);

        assertThat(restart(failed)).isPresent();
    }

    @Test
    void comparesEveryOrderOfAMessage() {
        UUID failed = fail("orders", ORDER_1, ORDER_2);

        succeed("orders", ORDER_3);
        fail(restart(failed).orElseThrow());

        succeed("orders", ORDER_3, ORDER_2);
        assertRestartRefused(failed);
    }

    @Test
    void doesNotUseAResultThatWasOvertakenBeforeItWasReadByOneForTheSameOrder() {
        Claim unread = messages.save(new byte[] {1}, LEASE);
        succeed("overtaken", ORDER_1, ORDER_2);

        InboundMessage overtaken = record(claimAgain(unread), "overtaken", ORDER_2);

        assertThat(overtaken.status()).isEqualTo(MessageStatus.FAILED);
        assertThat(overtaken.issues()).extracting(MessageIssue::code).containsExactly(Code.SUPERSEDED);
        assertRestartRefused(unread.messageId());
    }

    @Test
    void usesAResultThatWasOvertakenBeforeItWasReadBySomethingElse() {
        Claim unread = messages.save(new byte[] {1}, LEASE);
        succeed("unrelated", ADMISSION);
        succeed("unrelated", ORDER_1);

        assertThat(record(claimAgain(unread), "unrelated", ORDER_2).status()).isEqualTo(MessageStatus.RECEIVED);
    }

    @Test
    void restartsANewerMessageAfterAnOlderOneThatWasReadLate() {
        Claim older = messages.save(new byte[] {1}, LEASE);
        UUID newer = fail("read-late", ADMISSION);
        messages.recordSuccess(readLate(older, "read-late", ADMISSION), List.of());

        Claim restarted = restart(newer).orElseThrow();

        assertThat(record(restarted, "read-late", ADMISSION).status()).isEqualTo(MessageStatus.RETRY_PENDING);
        messages.recordSuccess(restarted, List.of());
    }

    /** Otherwise the older one would be written last, and undo the newer one. */
    @Test
    void letsARestartedMessageWaitForAnOlderOneThatWasReadLate() {
        Claim older = messages.save(new byte[] {1}, LEASE);
        UUID newer = fail("wait-for-late", ADMISSION);
        Claim late = readLate(older, "wait-for-late", ADMISSION);
        messages.recordRetry(late, LEASE, "test", List.of());

        Claim restarted = restart(newer).orElseThrow();
        assertThat(record(restarted, "wait-for-late", ADMISSION).status()).isEqualTo(MessageStatus.WAITING);

        Claim retried = claimAgain(late);
        assertThat(record(retried, "wait-for-late", ADMISSION).status()).isEqualTo(MessageStatus.RETRY_PENDING);
        messages.recordSuccess(retried, List.of());
        Claim next = messages.claimDue(LEASE).orElseThrow();
        assertThat(next.messageId()).isEqualTo(newer);
        messages.recordSuccess(next, List.of());
    }

    @Test
    void keepsTheOrderOfSeveralMessagesThatAreNewerThanOneReadLate() {
        Claim oldest = messages.save(new byte[] {1}, LEASE);
        UUID second = fail("several", ADMISSION);
        UUID third = fail("several", ADMISSION);
        messages.recordSuccess(readLate(oldest, "several", ADMISSION), List.of());

        Claim restartedSecond = restart(second).orElseThrow();
        Claim restartedThird = restart(third).orElseThrow();

        assertThat(record(restartedThird, "several", ADMISSION).status()).isEqualTo(MessageStatus.WAITING);
        assertThat(record(restartedSecond, "several", ADMISSION).status()).isEqualTo(MessageStatus.RETRY_PENDING);
        messages.recordSuccess(restartedSecond, List.of());
        messages.recordSuccess(messages.claimDue(LEASE).orElseThrow(), List.of());
        assertThat(messages.find(third)).map(InboundMessage::status).contains(MessageStatus.SUCCEEDED);
    }

    /** The newest one is not finished, so it keeps its place and would be written before the restarted one. */
    @Test
    void refusesARestartThatWouldBeWrittenAfterANewerMessage() {
        Claim oldest = messages.save(new byte[] {1}, LEASE);
        UUID failed = fail("in-between", ORDER_2, ORDER_3);
        Claim newest = read("in-between", ORDER_3);
        messages.recordRetry(newest, LEASE, "test", List.of());
        assertThat(record(claimAgain(oldest), "in-between", ORDER_2).status()).isEqualTo(MessageStatus.WAITING);

        assertRestartRefused(failed);

        fail(claimAgain(newest));
        assertThat(restart(failed)).isPresent();
        fail(claimAgain(oldest));
    }

    /** A result may need the patient that the admission creates. */
    @Test
    void letsAResultWaitForAnEarlierAdmission() {
        Claim admission = read("order", ADMISSION);
        Claim result = messages.save(new byte[] {1}, LEASE);

        assertThat(record(result, "order", ORDER_1).status()).isEqualTo(MessageStatus.WAITING);
        fail(admission);
        assertThat(messages.claimDue(LEASE)).map(Claim::messageId).contains(result.messageId());
    }

    private static InboundMessage record(Claim claim, String patient, String... writes) {
        return messages.recordReading(
                claim, writes[0].equals(ADMISSION) ? MessageType.ADMISSION : MessageType.LAB_RESULTS, "source", claim.messageId().toString(), patient, List.of(writes), List.of());
    }

    /** A message that is being written. */
    private static Claim read(String patient, String... writes) {
        Claim claim = messages.save(new byte[] {1}, LEASE);
        assertThat(record(claim, patient, writes).status()).isEqualTo(MessageStatus.RECEIVED);
        return claim;
    }

    /** Reads a message whose first attempt died before it knew the patient. */
    private static Claim readLate(Claim dead, String patient, String... writes) {
        Claim claim = claimAgain(dead);
        assertThat(record(claim, patient, writes).status()).isEqualTo(MessageStatus.RECEIVED);
        return claim;
    }

    private static void succeed(String patient, String... writes) {
        messages.recordSuccess(read(patient, writes), List.of());
    }

    private static UUID fail(String patient, String... writes) {
        return fail(read(patient, writes));
    }

    private static UUID fail(Claim claim) {
        return messages.recordFailure(claim, false, "test", List.of()).id();
    }

    private static Optional<Claim> restart(UUID id) {
        return messages.claimForRestart(id, LEASE);
    }

    /** As if the attempt had died and its lease had ended. */
    private static Claim claimAgain(Claim dead) {
        jdbc.sql("update inbound_message set due_at = now() where id = :id").param("id", dead.messageId()).update();
        Claim next = messages.claimDue(LEASE).orElseThrow();
        assertThat(next.messageId()).isEqualTo(dead.messageId());
        return next;
    }

    private static void assertRestartRefused(UUID id) {
        assertThatExceptionOfType(RestartRefusedException.class).isThrownBy(() -> restart(id))
                .withMessageStartingWith("A newer message");
    }
}
