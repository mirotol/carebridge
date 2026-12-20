package io.github.mirotol.carebridge.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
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
    private static final String PATIENT = "patient";
    private static final String VISIT_1 = "visit https://a.example/visit|1";
    private static final String VISIT_2 = "visit https://a.example/visit|2";
    private static final String ORDER_1 = "order https://a.example/order|1";
    private static final String ORDER_2 = "order https://a.example/order|2";
    private static final String ORDER_3 = "order https://a.example/order|3";

    private static final String SOURCE = "hospital-a";
    private static final TimeRange UNKNOWN = null;
    private static final TimeRange AT_8 = minute("2026-12-19T08:00:00Z");
    private static final TimeRange AT_9 = minute("2026-12-19T09:00:00Z");
    private static final TimeRange AT_10 = minute("2026-12-19T10:00:00Z");
    private static final TimeRange THAT_DAY =
            new TimeRange(Instant.parse("2026-12-19T00:00:00Z"), Instant.parse("2026-12-20T00:00:00Z"));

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
                            ('x', 'FAILED', 'not read', null, null, null),
                            ('x', 'SUCCEEDED', 'hospital-a', 'old visit', 3, array['admission'])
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

        succeed("migrated", PATIENT, VISIT_1);
        assertRestartRefused(oldAdmission);
    }

    /** Nobody recorded which visit the newer one wrote, so it may be the same. */
    @Test
    void neverUndoesAnAdmissionFromBeforeTheMigration() {
        Claim older = messages.save(new byte[] {1}, LEASE);
        jdbc.sql("update inbound_message set received_at = received_at - interval '1 day' where id = :id")
                .param("id", older.messageId()).update();

        assertThat(overtaken(older, "old visit", AT_10, PATIENT, VISIT_1)).containsOnly(PATIENT, VISIT_1);
        fail(older);
        assertThat(overtaken(messages.save(new byte[] {1}, LEASE), "old visit", AT_8, PATIENT, VISIT_1)).isEmpty();
    }

    @Test
    void comparesEachPartOfAnAdmissionOnItsOwn() {
        succeed("parts", AT_10, PATIENT, VISIT_1);

        assertThat(overtakenInNewMessage("parts", AT_9, PATIENT, VISIT_2)).containsOnly(PATIENT);
        assertThat(overtakenInNewMessage("parts", AT_9, PATIENT, VISIT_1)).containsOnly(PATIENT, VISIT_1);
        assertThat(overtakenInNewMessage("parts", AT_9, VISIT_2)).isEmpty();
        assertThat(overtakenInNewMessage("parts", AT_10, PATIENT, VISIT_1)).as("equal, so by arrival").isEmpty();

        succeed("parts-visit", AT_10, VISIT_1);
        assertThat(overtakenInNewMessage("parts-visit", AT_9, PATIENT, VISIT_1)).containsOnly(VISIT_1);
    }

    @Test
    void goesByTheOrderOfArrivalIfTheTimesDoNotDecide() {
        succeed("unclear", THAT_DAY, PATIENT);
        assertThat(overtakenInNewMessage("unclear", AT_9, PATIENT)).as("only the day is known").isEmpty();

        succeed("missing-first", UNKNOWN, PATIENT);
        assertThat(overtakenInNewMessage("missing-first", AT_9, PATIENT)).isEmpty();

        succeed("missing-last", AT_9, PATIENT);
        assertThat(overtakenInNewMessage("missing-last", UNKNOWN, PATIENT)).isEmpty();
    }

    /** The end of a range is the first moment that does not belong to it. */
    @Test
    void distinguishesTwoMinutesInARow() {
        succeed("minutes", minute("2026-12-19T09:01:00Z"), PATIENT);

        assertThat(overtakenInNewMessage("minutes", AT_9, PATIENT)).containsOnly(PATIENT);
    }

    @Test
    void neverComparesTheClocksOfTwoSources() {
        succeed("sources", AT_10, PATIENT);
        Claim other = messages.save(new byte[] {1}, LEASE);

        assertThat(record(other, "another source", "sources", AT_9, PATIENT).overtaken()).isEmpty();
        fail(other);
    }

    @Test
    void countsOnlyWhatHasBeenWritten() {
        fail(read("failed", AT_10, PATIENT));

        assertThat(overtakenInNewMessage("failed", AT_9, PATIENT)).isEmpty();
    }

    /**
     * The second message is newer than the first by arrival, and the third is newer than the second by arrival. But
     * the first is newer than the third by the clock. Nothing is right for all three, so the third is left out.
     */
    @Test
    void leavesOutAMessageIfTheTwoWaysOfComparingContradictEachOther() {
        succeed("circle", AT_10, PATIENT);
        succeed("circle", UNKNOWN, PATIENT);

        Claim third = messages.save(new byte[] {1}, LEASE);
        assertThat(overtaken(third, "circle", AT_9, PATIENT)).containsOnly(PATIENT);
        messages.recordRetry(third, LEASE, "test", List.of());
        Claim again = claimAgain(third);
        assertThat(overtaken(again, "circle", AT_9, PATIENT)).as("the same again").containsOnly(PATIENT);
        fail(again);
    }

    /** The newer one fails, the older one is written, and then somebody restarts the newer one. */
    @Test
    void restartsAMessageThatWasRecordedLaterThanOneThatArrivedAfterIt() {
        UUID newer = fail(read("recorded-later", AT_10, PATIENT, VISIT_1));
        succeed("recorded-later", AT_9, PATIENT, VISIT_1);

        Claim restarted = restart(newer).orElseThrow();
        assertThat(overtaken(restarted, "recorded-later", AT_10, PATIENT, VISIT_1)).isEmpty();
        fail(restarted);
    }

    @Test
    void restartsAnAdmissionForThePartThatIsNotOutdated() {
        UUID failed = fail(read("left-over", AT_9, PATIENT, VISIT_1));
        succeed("left-over", AT_10, PATIENT, VISIT_2);

        Claim restarted = restart(failed).orElseThrow();
        assertThat(overtaken(restarted, "left-over", AT_9, PATIENT, VISIT_1)).containsOnly(PATIENT);
        fail(restarted);

        // Now nothing is left of it, although no single message has written both parts again.
        succeed("left-over", AT_10, VISIT_1);
        assertRestartRefused(failed);
    }

    /** It would not wait for the older one, which has its place behind it, and both would write at once. */
    @Test
    void refusesARestartWhileAMessageWithOlderDataIsBeingWritten() {
        UUID newer = fail(read("older-busy", AT_10, PATIENT, VISIT_1));
        Claim older = read("older-busy", AT_9, PATIENT, VISIT_2);

        assertRestartRefused(newer, "Another message");
        messages.recordRetry(older, LEASE, "test", List.of());

        Claim restarted = restart(newer).orElseThrow();
        assertThat(overtaken(restarted, "older-busy", AT_10, PATIENT, VISIT_1)).isEmpty();
        messages.recordSuccess(restarted, List.of());
        Claim again = claimAgain(older);
        assertThat(overtaken(again, "older-busy", AT_9, PATIENT, VISIT_2)).containsOnly(PATIENT);
        fail(again);
    }

    /** The newer one may still fail, so the overtaken one waits to see what is left for it. */
    @Test
    void letsAnAdmissionThatWasOvertakenBeforeItWasReadWaitForTheNewerOne() {
        Claim unread = messages.save(new byte[] {1}, LEASE);
        Claim newer = read("unread", AT_10, PATIENT, VISIT_2);

        Claim late = claimAgain(unread);
        assertThat(record(late, SOURCE, "unread", AT_9, PATIENT, VISIT_1).message().status())
                .isEqualTo(MessageStatus.WAITING);
        messages.recordSuccess(newer, List.of());

        Claim again = claimAgain(unread);
        assertThat(overtaken(again, "unread", AT_9, PATIENT, VISIT_1)).containsOnly(PATIENT);
        fail(again);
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
        UUID failed = fail("admissions", PATIENT);
        succeed("admissions", PATIENT);

        assertRestartRefused(failed);
    }

    @Test
    void restartsAnAdmissionAfterANewerResult() {
        UUID failed = fail("admission-result", PATIENT);
        succeed("admission-result", ORDER_1);

        assertThat(restart(failed)).isPresent();
    }

    @Test
    void restartsAResultAfterANewerAdmission() {
        UUID failed = fail("result-admission", ORDER_1);
        succeed("result-admission", PATIENT);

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

        assertRestartRefused(failed, "Another message");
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
        succeed("unrelated", PATIENT);
        succeed("unrelated", ORDER_1);

        assertThat(record(claimAgain(unread), "unrelated", ORDER_2).status()).isEqualTo(MessageStatus.RECEIVED);
    }

    @Test
    void restartsANewerMessageAfterAnOlderOneThatWasReadLate() {
        Claim older = messages.save(new byte[] {1}, LEASE);
        UUID newer = fail("read-late", PATIENT);
        messages.recordSuccess(readLate(older, "read-late", PATIENT), List.of());

        Claim restarted = restart(newer).orElseThrow();

        assertThat(record(restarted, "read-late", PATIENT).status()).isEqualTo(MessageStatus.RETRY_PENDING);
        messages.recordSuccess(restarted, List.of());
    }

    /** Otherwise the older one would be written last, and undo the newer one. */
    @Test
    void letsARestartedMessageWaitForAnOlderOneThatWasReadLate() {
        Claim older = messages.save(new byte[] {1}, LEASE);
        UUID newer = fail("wait-for-late", PATIENT);
        Claim late = readLate(older, "wait-for-late", PATIENT);
        messages.recordRetry(late, LEASE, "test", List.of());

        Claim restarted = restart(newer).orElseThrow();
        assertThat(record(restarted, "wait-for-late", PATIENT).status()).isEqualTo(MessageStatus.WAITING);

        Claim retried = claimAgain(late);
        assertThat(record(retried, "wait-for-late", PATIENT).status()).isEqualTo(MessageStatus.RETRY_PENDING);
        messages.recordSuccess(retried, List.of());
        Claim next = messages.claimDue(LEASE).orElseThrow();
        assertThat(next.messageId()).isEqualTo(newer);
        messages.recordSuccess(next, List.of());
    }

    @Test
    void keepsTheOrderOfSeveralMessagesThatAreNewerThanOneReadLate() {
        Claim oldest = messages.save(new byte[] {1}, LEASE);
        UUID second = fail("several", PATIENT);
        UUID third = fail("several", PATIENT);
        messages.recordSuccess(readLate(oldest, "several", PATIENT), List.of());

        Claim restartedSecond = restart(second).orElseThrow();
        Claim restartedThird = restart(third).orElseThrow();

        assertThat(record(restartedThird, "several", PATIENT).status()).isEqualTo(MessageStatus.WAITING);
        assertThat(record(restartedSecond, "several", PATIENT).status()).isEqualTo(MessageStatus.RETRY_PENDING);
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

        assertRestartRefused(failed, "Another message");

        fail(claimAgain(newest));
        assertThat(restart(failed)).isPresent();
        fail(claimAgain(oldest));
    }

    /** A result may need the patient that the admission creates. */
    @Test
    void letsAResultWaitForAnEarlierAdmission() {
        Claim admission = read("order", PATIENT);
        Claim result = messages.save(new byte[] {1}, LEASE);

        assertThat(record(result, "order", ORDER_1).status()).isEqualTo(MessageStatus.WAITING);
        fail(admission);
        assertThat(messages.claimDue(LEASE)).map(Claim::messageId).contains(result.messageId());
    }

    private static InboundMessage record(Claim claim, String patient, String... writes) {
        return record(claim, SOURCE, patient, UNKNOWN, writes).message();
    }

    private static Reading record(
            Claim claim, String source, String patient, TimeRange recordedAt, String... writes) {
        return messages.recordReading(
                claim, writes[0].startsWith("order ") ? MessageType.LAB_RESULTS : MessageType.ADMISSION, source,
                claim.messageId().toString(), new PatientWrites(patient, List.of(writes), recordedAt), List.of());
    }

    /** What a message must not write, if it is read now. */
    private static Set<String> overtaken(Claim claim, String patient, TimeRange recordedAt, String... writes) {
        Reading reading = record(claim, SOURCE, patient, recordedAt, writes);
        assertThat(reading.message().status()).isIn(MessageStatus.RECEIVED, MessageStatus.RETRY_PENDING);
        return reading.overtaken();
    }

    /** The same for a message that arrives now. It fails afterwards, so that it does not count for the next one. */
    private static Set<String> overtakenInNewMessage(String patient, TimeRange recordedAt, String... writes) {
        Claim claim = messages.save(new byte[] {1}, LEASE);
        Set<String> overtaken = overtaken(claim, patient, recordedAt, writes);
        fail(claim);
        return overtaken;
    }

    private static TimeRange minute(String start) {
        return new TimeRange(Instant.parse(start), Instant.parse(start).plusSeconds(60));
    }

    /** A message that is being written. */
    private static Claim read(String patient, String... writes) {
        return read(patient, UNKNOWN, writes);
    }

    private static Claim read(String patient, TimeRange recordedAt, String... writes) {
        Claim claim = messages.save(new byte[] {1}, LEASE);
        assertThat(record(claim, SOURCE, patient, recordedAt, writes).message().status())
                .isEqualTo(MessageStatus.RECEIVED);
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

    private static void succeed(String patient, TimeRange recordedAt, String... writes) {
        messages.recordSuccess(read(patient, recordedAt, writes), List.of());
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
        assertRestartRefused(id, "A newer message");
    }

    private static void assertRestartRefused(UUID id, String reason) {
        assertThatExceptionOfType(RestartRefusedException.class).isThrownBy(() -> restart(id))
                .withMessageStartingWith(reason);
    }
}
