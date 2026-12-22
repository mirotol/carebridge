package io.github.mirotol.carebridge.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.zaxxer.hikari.HikariDataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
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

    /** Far more than any test needs. Whoever is still waiting then is waiting for good. */
    private static final Duration TIME_LIMIT = Duration.ofSeconds(20);

    private static HikariDataSource dataSource;
    private static JdbcClient jdbc;
    private static TransactionTemplate transaction;
    private static MessageStore messages;

    @BeforeAll
    static void start() {
        DATABASE.start();
        // A pool, as in the application. The tests with several threads would otherwise mostly open connections.
        dataSource = new HikariDataSource();
        dataSource.setJdbcUrl(DATABASE.getJdbcUrl());
        dataSource.setUsername(DATABASE.getUsername());
        dataSource.setPassword(DATABASE.getPassword());
        jdbc = JdbcClient.create(dataSource);
        transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        messages = new MessageStore(jdbc, JsonMapper.builder().build(), transaction);

        Flyway.configure().dataSource(dataSource).target("8").load().migrate();
        // Read and given up before the store recorded what a message writes.
        jdbc.sql("""
                        insert into inbound_message (payload, status, patient_key, patient_order)
                        values ('x', 'FAILED', 'migrated', nextval('inbound_message_patient_order'))
                        """).update();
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
        dataSource.close();
        DATABASE.stop();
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

    @Test
    void letsAMergeWaitForTheEarlierMessagesOfBothPatients() {
        Claim survivor = read("both-a", VISIT_1);
        Claim retired = read("both-b", VISIT_2);
        Claim merge = messages.save(new byte[] {1}, LEASE);

        assertThat(recordMerge(merge, "both-a", "both-b").message().status()).isEqualTo(MessageStatus.WAITING);
        fail(survivor);
        assertThat(messages.claimDue(LEASE)).as("the retired one is not finished").isEmpty();
        fail(retired);

        assertThat(messages.claimDue(LEASE)).map(Claim::messageId).contains(merge.messageId());
        fail(merge.messageId());
    }

    @Test
    void letsLaterMessagesOfBothPatientsWaitForAMerge() {
        Claim merge = readMerge("later-a", "later-b");
        Claim retired = messages.save(new byte[] {1}, LEASE);
        Claim survivor = messages.save(new byte[] {1}, LEASE);

        assertThat(record(retired, "later-b", VISIT_1).status()).isEqualTo(MessageStatus.WAITING);
        assertThat(record(survivor, "later-a", VISIT_2).status()).isEqualTo(MessageStatus.WAITING);
        assertThat(messages.claimDue(LEASE)).isEmpty();
        messages.recordSuccess(merge, List.of());

        // Both are in one queue now, in the order in which they were read.
        assertThat(messages.claimDue(LEASE)).map(Claim::messageId).contains(retired.messageId());
        assertThat(messages.claimDue(LEASE)).isEmpty();
        fail(retired.messageId());
        assertThat(messages.claimDue(LEASE)).map(Claim::messageId).contains(survivor.messageId());
        fail(survivor.messageId());
    }

    @Test
    void keepsTheMessagesOfTwoPatientsApartIfTheirMergeFails() {
        fail(readMerge("apart-a", "apart-b"));

        Claim survivor = read("apart-a", VISIT_1);
        Claim retired = read("apart-b", VISIT_1);

        assertThat(messages.findSurvivingKey("apart-b")).isEmpty();
        fail(survivor);
        fail(retired);
    }

    /** Whichever is read first is written first. The numbers are swapped in every second round. */
    @ParameterizedTest
    @ValueSource(strings = {"a c", "b a", "c b"})
    void letsOneOfTwoMergesWaitIfTheyAreReadAtTheSameTime(String other) throws Exception {
        for (int round = 0; round < 20; round++) {
            String prefix = "merges " + other + round + " ";
            Claim first = messages.save(new byte[] {1}, LEASE);
            Claim second = messages.save(new byte[] {1}, LEASE);
            String[] patients = other.split(" ");

            List<Reading> readings = atTheSameTime(List.of(
                    () -> recordMerge(first, prefix + "a", prefix + "b"),
                    () -> recordMerge(second, prefix + patients[0], prefix + patients[1])));

            assertThat(readings).extracting(reading -> reading.message().status())
                    .containsExactlyInAnyOrder(MessageStatus.RECEIVED, MessageStatus.WAITING);
            boolean isFirst = readings.getFirst().message().status() == MessageStatus.RECEIVED;
            messages.recordSuccess(isFirst ? first : second, List.of());
            Claim waiting = messages.claimDue(LEASE).orElseThrow();
            assertThat(waiting.messageId()).isEqualTo((isFirst ? second : first).messageId());
            fail(waiting);
        }
    }

    /** The second one says that the survivor is retired. The caller rejects it, and must be able to see why. */
    @Test
    void tellsAMergeThatItsSurvivorIsRetired() {
        Claim first = readMerge("opposite-a", "opposite-b");
        Claim opposite = messages.save(new byte[] {1}, LEASE);
        assertThat(recordMerge(opposite, "opposite-b", "opposite-a").message().status())
                .isEqualTo(MessageStatus.WAITING);
        messages.recordSuccess(first, List.of());

        Claim again = claimAgain(opposite);
        Reading reading = recordMerge(again, "opposite-b", "opposite-a");

        assertThat(reading.message().status()).isEqualTo(MessageStatus.RECEIVED);
        assertThat(reading.survivingKey()).isEqualTo("opposite-a");
        assertThat(messages.findSurvivingKey("opposite-a")).isEmpty();
        // Not what a caller should do, but it must not end in a circle.
        messages.recordSuccess(again, List.of());
        assertThat(messages.findSurvivingKey("opposite-a")).isEmpty();
        assertThat(messages.findSurvivingKey("opposite-b")).contains("opposite-a");
    }

    @Test
    void recordsAMergeThatWasDoneAlready() {
        merge("again-a", "again-b");

        Claim repeated = messages.save(new byte[] {1}, LEASE);
        assertThat(recordMerge(repeated, "again-a", "again-b").survivingKey()).isNull();
        assertThat(messages.findSurvivingKey("again-b")).contains("again-a");

        assertThat(messages.recordSuccess(repeated, List.of()).status()).isEqualTo(MessageStatus.SUCCEEDED);
        assertThat(messages.findSurvivingKey("again-b")).contains("again-a");
    }

    @Test
    void putsAMessageThatIsReadAfterAMergeIntoTheQueueOfTheSurvivor() {
        merge("after-a", "after-b");
        Claim survivor = read("after-a", VISIT_1);
        Claim retired = messages.save(new byte[] {1}, LEASE);

        assertThat(record(retired, "after-b", VISIT_2).status()).isEqualTo(MessageStatus.WAITING);
        fail(survivor);

        assertSurvivor("after-a", claimAgain(retired), "after-b");
        assertThat(messages.findPatientKey(retired.messageId())).contains("after-a");
        assertThat(messages.findSurvivingKey("after-a")).isEmpty();
        assertThat(messages.findSurvivingKey("never heard of")).isEmpty();
    }

    /** Its first attempt died before it knew the patient, so the merge could not wait for it. */
    @Test
    void usesAResultForARetiredNumberThatArrivedBeforeTheMergeAndIsReadAfterIt() {
        Claim unread = messages.save(new byte[] {1}, LEASE);
        merge("unread-a", "unread-b");

        assertSurvivor("unread-a", claimAgain(unread), "unread-b", ORDER_1);
    }

    /** The merge wants to be recorded while a message for the retired number is being read. */
    @Test
    void recordsAMergeAfterAMessageThatIsBeingRead() throws Exception {
        Claim merge = readMerge("reading-a", "reading-b");
        Claim message = messages.save(new byte[] {1}, LEASE);

        List<Object> results = whileTheFirstIsNotCommitted(
                () -> record(message, "reading-b", VISIT_1).status(),
                () -> messages.recordSuccess(merge, List.of()).status());

        assertThat(results).containsExactly(MessageStatus.WAITING, MessageStatus.SUCCEEDED);
        assertThat(messages.findPatientKey(message.messageId())).contains("reading-a");
        assertSurvivor("reading-a", claimAgain(message), "reading-b");
    }

    /** The other way round: the message is read while the merge is being recorded. */
    @Test
    void readsAMessageAfterAMergeThatIsBeingRecorded() throws Exception {
        Claim merge = readMerge("recording-a", "recording-b");
        Claim message = messages.save(new byte[] {1}, LEASE);

        List<Object> results = whileTheFirstIsNotCommitted(
                () -> messages.recordSuccess(merge, List.of()).status(),
                () -> record(message, SOURCE, "recording-b", UNKNOWN, VISIT_1).survivingKey());

        assertThat(results).containsExactly(MessageStatus.SUCCEEDED, "recording-a");
        fail(message.messageId());
    }

    /** The restart has found out whose message it is, and then the queues are joined. */
    @Test
    void restartsAMessageWhileAMergeIsBeingRecorded() throws Exception {
        UUID failed = fail("restarting-b", VISIT_1);
        Claim merge = readMerge("restarting-a", "restarting-b");

        List<Object> results = whileTheFirstIsNotCommitted(
                () -> messages.recordSuccess(merge, List.of()).status(),
                () -> restart(failed).orElseThrow());

        assertSurvivor("restarting-a", (Claim) results.getLast(), "restarting-b");
    }

    @Test
    void followsSeveralMergesInARow() {
        UUID failed = fail("chain-c", VISIT_1);
        merge("chain-b", "chain-c");
        assertThat(messages.findSurvivingKey("chain-c")).contains("chain-b");
        merge("chain-a", "chain-b");

        assertThat(messages.findSurvivingKey("chain-c")).contains("chain-a");
        assertThat(messages.findSurvivingKey("chain-b")).contains("chain-a");
        assertThat(messages.findSurvivingKey("chain-a")).isEmpty();
        assertSurvivor("chain-a", messages.save(new byte[] {1}, LEASE), "chain-c");
        assertSurvivor("chain-a", restart(failed).orElseThrow(), "chain-c");
    }

    /** A merge that is waiting names the number that the one before it retires, as its survivor or as the other. */
    @ParameterizedTest
    @ValueSource(strings = {"b c", "c b"})
    void movesAWaitingMergeWithTheNumberThatItNames(String numbers) {
        String prefix = "waiting " + numbers + " ";
        Claim first = readMerge(prefix + "a", prefix + "b");
        Claim second = messages.save(new byte[] {1}, LEASE);
        assertThat(recordMerge(second, prefix + numbers.split(" ")[0], prefix + numbers.split(" ")[1])
                .message().status()).isEqualTo(MessageStatus.WAITING);
        messages.recordSuccess(first, List.of());

        Claim message = messages.save(new byte[] {1}, LEASE);
        assertThat(record(message, prefix + "a", VISIT_1).status()).isEqualTo(MessageStatus.WAITING);

        assertThat(messages.claimDue(LEASE)).map(Claim::messageId).contains(second.messageId());
        assertThat(messages.claimDue(LEASE)).isEmpty();
        fail(second.messageId());
        assertThat(messages.claimDue(LEASE)).map(Claim::messageId).contains(message.messageId());
        fail(message.messageId());
    }

    /** What the message writes makes no difference: a merge writes none of these. */
    @ParameterizedTest
    @ValueSource(strings = {"busy-a", "busy-b"})
    void neverRestartsAMergeWhileAnotherMessageForOneOfThePatientsIsBeingWritten(String patient) {
        UUID merge = fail(readMerge("busy-a", "busy-b"));
        Claim running = read(patient, ORDER_1);

        assertRestartRefused(merge, "Another message");
        messages.recordRetry(running, LEASE, "test", List.of());

        // Now the other one waits, because its place is behind the merge.
        Claim restarted = restart(merge).orElseThrow();
        assertThat(recordMerge(restarted, "busy-a", "busy-b").message().status())
                .isEqualTo(MessageStatus.RETRY_PENDING);
        assertThat(messages.claimDue(LEASE)).isEmpty();
        fail(restarted);
        fail(claimAgain(running));
    }

    @ParameterizedTest
    @ValueSource(strings = {"running-a", "running-b"})
    void neverRestartsAnotherMessageWhileAMergeIsBeingWritten(String patient) {
        UUID before = fail(patient, ORDER_1);
        UUID merge = fail(readMerge("running-a", "running-b"));
        UUID behind = fail(patient, ORDER_2);
        Claim running = restart(merge).orElseThrow();
        assertThat(recordMerge(running, "running-a", "running-b").message().status())
                .isEqualTo(MessageStatus.RETRY_PENDING);

        assertRestartRefused(before, "Another message");
        Claim restarted = restart(behind).orElseThrow();
        assertThat(record(restarted, patient, ORDER_2).status()).isEqualTo(MessageStatus.WAITING);

        fail(running);
        assertThat(messages.claimDue(LEASE)).map(Claim::messageId).contains(behind);
        fail(behind);
    }

    /** It failed because the surviving patient was missing, for example. */
    @Test
    void restartsAMergeAfterNewerMessagesForBothPatients() {
        UUID merge = fail(readMerge("newer-a", "newer-b"));
        succeed("newer-a", PATIENT, VISIT_1);
        succeed("newer-b", PATIENT, VISIT_2);

        Claim restarted = restart(merge).orElseThrow();
        assertThat(recordMerge(restarted, "newer-a", "newer-b").message().status())
                .isEqualTo(MessageStatus.RETRY_PENDING);
        messages.recordSuccess(restarted, List.of());
        assertThat(messages.findSurvivingKey("newer-b")).contains("newer-a");
    }

    @Test
    void refusesToRestartAMergeAfterANewerOneOfTheSameNumber() {
        UUID failed = fail(readMerge("replaced-a", "replaced-b"));
        merge("replaced-c", "replaced-b");

        assertRestartRefused(failed);
    }

    /** Both were overtaken before they were read, and got a place before all others. It must not be the same one. */
    @Test
    void neverRestartsAnOvertakenMergeNextToAnOvertakenResult() {
        Claim result = messages.save(new byte[] {1}, LEASE);
        Claim merge = messages.save(new byte[] {1}, LEASE);
        Claim newerResult = read("overtaken-b", ORDER_1);
        assertThat(record(claimAgain(result), "overtaken-b", ORDER_1).status()).isEqualTo(MessageStatus.FAILED);
        fail(newerResult);
        Claim newerMerge = readMerge("overtaken-a", "overtaken-b");
        assertThat(recordMerge(claimAgain(merge), "overtaken-a", "overtaken-b").message().status())
                .isEqualTo(MessageStatus.FAILED);
        fail(newerMerge);

        Claim restarted = restart(result.messageId()).orElseThrow();
        assertRestartRefused(merge.messageId(), "Another message");
        fail(restarted);
        restarted = restart(merge.messageId()).orElseThrow();
        assertRestartRefused(result.messageId(), "Another message");
        fail(restarted);
    }

    /** The merge may have reached the FHIR server, but nobody has recorded that. The next attempt does it. */
    @Test
    void remembersNothingOfAMergeUntilItsSuccessIsRecorded() {
        Claim dead = readMerge("crash-a", "crash-b");
        Claim later = messages.save(new byte[] {1}, LEASE);
        assertThat(record(later, "crash-b", VISIT_1).status()).isEqualTo(MessageStatus.WAITING);

        Claim next = claimAgain(dead);
        assertThatExceptionOfType(ClaimLostException.class)
                .isThrownBy(() -> messages.recordSuccess(dead, List.of()));
        assertThat(messages.findSurvivingKey("crash-b")).isEmpty();
        assertThat(messages.findPatientKey(later.messageId())).contains("crash-b");

        assertThat(recordMerge(next, "crash-a", "crash-b").message().status()).isEqualTo(MessageStatus.RECEIVED);
        messages.recordSuccess(next, List.of());
        assertThat(messages.findSurvivingKey("crash-b")).contains("crash-a");
        assertSurvivor("crash-a", claimAgain(later), "crash-b");
    }

    /** CareBridge stops, or loses the database, after all is written and before it is committed. */
    @Test
    void recordsAMergeAsAWholeOrNotAtAll() {
        UUID failed = fail("whole-b", VISIT_1);
        Claim merge = readMerge("whole-a", "whole-b");

        transaction.executeWithoutResult(status -> {
            messages.recordSuccess(merge, List.of());
            assertThat(messages.findPatientKey(failed)).contains("whole-a");
            status.setRollbackOnly();
        });

        assertThat(messages.find(merge.messageId())).map(InboundMessage::status).contains(MessageStatus.RECEIVED);
        assertThat(messages.findSurvivingKey("whole-b")).isEmpty();
        assertThat(messages.findPatientKey(failed)).contains("whole-b");
        messages.recordSuccess(merge, List.of());
        assertThat(messages.findPatientKey(failed)).contains("whole-a");
    }

    /** The patient's own data belongs to the record number, but a visit belongs to the person. */
    @Test
    void comparesVisitsAndOrdersAcrossBothNumbersButPatientDataWithinOne() {
        succeed("compare-b", AT_10, "patient compare-b", VISIT_1);
        merge("compare-a", "compare-b");

        assertThat(overtakenInNewMessage("compare-a", AT_9, "patient compare-a", VISIT_1))
                .as("written with the old number, before the merge").containsOnly(VISIT_1);

        succeed("compare-a", AT_10, "patient compare-a", VISIT_2);
        assertThat(overtakenInNewMessage("compare-b", AT_9, VISIT_2)).as("a late message").containsOnly(VISIT_2);
        assertThat(overtakenInNewMessage("compare-b", AT_9, "patient compare-b")).containsOnly("patient compare-b");
        succeed("compare-b", AT_10, VISIT_1);
        assertThat(overtakenInNewMessage("compare-a", AT_8, VISIT_1)).containsOnly(VISIT_1);

        UUID result = fail("compare-b", ORDER_1);
        succeed("compare-a", ORDER_1);
        assertRestartRefused(result);
    }

    /**
     * Several workers and everything at once: messages for four numbers, merges among them, attempts that fail and
     * restarts. A merge is never written next to another message for one of its patients, nobody waits for good, and
     * in the end all four numbers are one patient. Two results for different orders can be written side by side after
     * a restart, because neither can undo the other.
     */
    @Test
    void neverWritesAMergeNextToAnotherMessageForItsPatients() throws Exception {
        List<String> numbers = List.of("all-a", "all-b", "all-c", "all-d");
        // The number that survives and the one that is retired. The last one goes the other way.
        Map<Integer, List<String>> merges = Map.of(20, List.of("all-b", "all-c"), 40, List.of("all-a", "all-b"),
                41, List.of("all-a", "all-d"), 60, List.of("all-d", "all-a"));
        var patients = new ConcurrentHashMap<UUID, List<String>>();
        for (int i = 0; i < 80; i++) {
            UUID id = messages.save(new byte[] {1}, Duration.ZERO).messageId();
            patients.put(id, merges.getOrDefault(i, List.of(numbers.get(i % numbers.size()))));
        }
        var busy = new HashMap<String, List<Boolean>>();
        Set<UUID> restarted = ConcurrentHashMap.newKeySet();
        Callable<Boolean> worker = () -> {
            while (!haveAllSucceeded(patients.keySet())) {
                Optional<Claim> due = messages.claimDue(LEASE);
                if (due.isEmpty()) {
                    Thread.sleep(5);
                    continue;
                }
                write(due.get(), patients.get(due.get().messageId()), busy, restarted);
            }
            return true;
        };

        assertThat(atTheSameTime(Collections.nCopies(6, worker))).containsOnly(true);

        assertThat(restarted).isNotEmpty();
        assertThat(patients.keySet()).allSatisfy(id ->
                assertThat(messages.find(id)).map(InboundMessage::status).contains(MessageStatus.SUCCEEDED));
        assertThat(patients.keySet()).extracting(id -> messages.findPatientKey(id).orElseThrow())
                .containsOnly(messages.findSurvivingKey("all-c").orElseThrow());
    }

    /**
     * One attempt as the processor makes it. The first one of every merge and of every fifth other message fails, and
     * is restarted when others have had the time to start.
     *
     * @param busy for each patient, the messages that are being written, and whether each is a merge
     */
    private static void write(Claim claim, List<String> numbers, Map<String, List<Boolean>> busy, Set<UUID> restarted)
            throws InterruptedException {
        boolean isMerge = numbers.size() == 2;
        Reading reading = isMerge
                ? recordMerge(claim, numbers.getFirst(), numbers.getLast())
                : record(claim, SOURCE, numbers.getFirst(), UNKNOWN, "order " + claim.messageId());
        if (reading.message().status() == MessageStatus.WAITING) {
            return;
        }
        var mine = new HashSet<String>();
        for (String number : numbers) {
            mine.add(messages.findSurvivingKey(number).orElse(number));
        }
        synchronized (busy) {
            for (String patient : mine) {
                List<Boolean> others = busy.computeIfAbsent(patient, key -> new ArrayList<>());
                assertThat(others.isEmpty() || !isMerge && !others.contains(true))
                        .as("nobody disturbs a merge").isTrue();
                others.add(isMerge);
            }
        }
        Thread.sleep(2);
        synchronized (busy) {
            mine.forEach(patient -> busy.get(patient).remove((Object) isMerge));
        }
        if ((isMerge || claim.messageId().hashCode() % 5 == 0) && restarted.add(claim.messageId())) {
            fail(claim);
            Thread.sleep(5);
            Optional<Claim> again = Optional.empty();
            while (again.isEmpty()) {
                try {
                    again = restart(claim.messageId());
                } catch (RestartRefusedException e) {
                    Thread.sleep(5);
                }
            }
            write(again.get(), numbers, busy, restarted);
        } else {
            messages.recordSuccess(claim, List.of());
        }
    }

    private static boolean haveAllSucceeded(Set<UUID> ids) {
        return jdbc.sql("select count(*) from inbound_message where id in (:ids) and status <> 'SUCCEEDED'")
                .param("ids", ids).query(Integer.class).single() == 0;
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

    /** There is no type for a merge yet. That of a result stands in for it, because neither can be used in parts. */
    private static Reading recordMerge(Claim claim, String survivor, String retired) {
        return messages.recordReading(claim, MessageType.LAB_RESULTS, SOURCE, claim.messageId().toString(),
                new PatientWrites(survivor, List.of("merge " + retired), UNKNOWN, retired), List.of());
    }

    /** A merge that is being written. */
    private static Claim readMerge(String survivor, String retired) {
        Claim claim = messages.save(new byte[] {1}, LEASE);
        assertThat(recordMerge(claim, survivor, retired).message().status()).isEqualTo(MessageStatus.RECEIVED);
        return claim;
    }

    private static void merge(String survivor, String retired) {
        messages.recordSuccess(readMerge(survivor, retired), List.of());
    }

    /** Reads a message with a retired number, which can be written at once, and lets it fail. */
    private static void assertSurvivor(String expected, Claim claim, String retired, String... writes) {
        Reading reading = record(claim, SOURCE, retired, UNKNOWN, writes.length == 0 ? new String[] {VISIT_1} : writes);
        assertThat(reading.message().status()).isIn(MessageStatus.RECEIVED, MessageStatus.RETRY_PENDING);
        assertThat(reading.survivingKey()).isEqualTo(expected);
        fail(claim);
    }

    /** Fails if one of them throws, for example because of a deadlock, or does not end. */
    private static <T> List<T> atTheSameTime(List<Callable<T>> actions) throws Exception {
        var start = new CyclicBarrier(actions.size());
        ExecutorService threads = Executors.newFixedThreadPool(actions.size());
        try {
            var finished = new ExecutorCompletionService<T>(threads);
            List<Future<T>> running = actions.stream().map(action -> finished.submit(() -> {
                start.await();
                return action.call();
            })).toList();
            long end = System.nanoTime() + TIME_LIMIT.toNanos();
            for (int i = 0; i < running.size(); i++) {
                // Whoever ends first is looked at first. If one throws, the others may wait for it for good.
                Future<T> next = finished.poll(end - System.nanoTime(), TimeUnit.NANOSECONDS);
                assertThat(next).as("one that has ended within the time limit").isNotNull();
                next.get();
            }
            return running.stream().map(Future::resultNow).toList();
        } finally {
            threads.shutdownNow();
        }
    }

    /** Starts the second action when the first is done but not committed, and checks that it waits for that. */
    private static List<Object> whileTheFirstIsNotCommitted(Callable<Object> first, Callable<Object> second)
            throws Exception {
        var isDone = new CountDownLatch(1);
        var mayCommit = new CountDownLatch(1);
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            Future<Object> firstResult = threads.submit(() -> transaction.execute(status -> {
                try {
                    Object result = first.call();
                    isDone.countDown();
                    assertThat(mayCommit.await(TIME_LIMIT.toMillis(), TimeUnit.MILLISECONDS)).isTrue();
                    return result;
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }));
            assertThat(isDone.await(TIME_LIMIT.toMillis(), TimeUnit.MILLISECONDS)).isTrue();
            Future<Object> secondResult = threads.submit(second);
            awaitSomebodyWaitingForALock();
            assertThat(secondResult.isDone()).isFalse();
            mayCommit.countDown();
            return List.of(firstResult.get(TIME_LIMIT.toMillis(), TimeUnit.MILLISECONDS),
                    secondResult.get(TIME_LIMIT.toMillis(), TimeUnit.MILLISECONDS));
        } finally {
            mayCommit.countDown();
            threads.shutdownNow();
        }
    }

    private static void awaitSomebodyWaitingForALock() throws InterruptedException {
        long end = System.nanoTime() + TIME_LIMIT.toNanos();
        while (!jdbc.sql("select exists (select 1 from pg_locks where locktype = 'advisory' and not granted)")
                .query(Boolean.class).single()) {
            assertThat(System.nanoTime()).as("the second one should wait").isLessThan(end);
            Thread.sleep(5);
        }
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

    /** The same for a message that somebody has claimed again. */
    private static void fail(UUID id) {
        int attempt = messages.findAttempts(id).getLast().number();
        fail(new Claim(id, attempt, 0, Instant.EPOCH, new byte[0]));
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
