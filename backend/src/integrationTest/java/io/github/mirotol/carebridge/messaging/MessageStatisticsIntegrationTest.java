package io.github.mirotol.carebridge.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

import io.github.mirotol.carebridge.ComposeFile;
import io.github.mirotol.carebridge.messaging.MessageIssue.Code;
import tools.jackson.databind.json.JsonMapper;

/** Counts messages that the real store has recorded, with a real database. */
class MessageStatisticsIntegrationTest {

    private static final Duration LEASE = Duration.ofMinutes(15);
    private static final Duration GRACE = Duration.ofMinutes(5);
    private static final PostgreSQLContainer DATABASE = new PostgreSQLContainer(ComposeFile.image("app-db"));

    private static final CountsBySource NOTHING = new CountsBySource(Map.of(), MessageCounts.NONE);

    private static JdbcClient jdbc;
    private static MessageStore store;
    private static MessageStatistics statistics;

    @BeforeAll
    static void start() {
        DATABASE.start();
        var dataSource = new DriverManagerDataSource(
                DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
        Flyway.configure().dataSource(dataSource).load().migrate();
        jdbc = JdbcClient.create(dataSource);
        store = new MessageStore(jdbc, JsonMapper.builder().build(),
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)));
        statistics = new MessageStatistics(jdbc);
    }

    @AfterAll
    static void stop() {
        DATABASE.stop();
    }

    @BeforeEach
    void beginWithoutMessages() {
        jdbc.sql("truncate inbound_message cascade").update();
    }

    @Test
    void saysNothingAboutAnEmptyDatabase() {
        assertThat(statistics.findLastReceivedAt("adt")).isEmpty();
        assertThat(statistics.countBySourceSince(Instant.EPOCH)).isEqualTo(NOTHING);
        assertThat(statistics.findQueueState(GRACE)).isEqualTo(new QueueState(0, 0, 0, 0, null));
    }

    @Test
    void findsTheNewestMessageOfASourceWhateverBecameOfIt() {
        Instant now = statistics.now();
        arrivedAt(now.minusSeconds(300), succeed("adt", "1"));
        arrivedAt(now.minusSeconds(200), reject("adt"));
        arrivedAt(now.minusSeconds(100), succeed("lab", "2"));
        arrivedAt(now.minusSeconds(50), reject(null));

        assertThat(statistics.findLastReceivedAt("adt")).contains(now.minusSeconds(200));
        assertThat(statistics.findLastReceivedAt("lab")).contains(now.minusSeconds(100));
        assertThat(statistics.findLastReceivedAt("other")).isEmpty();
    }

    @Test
    void countsEachMessageOnceBySourceAndOutcome() {
        succeed("adt", "1");
        reject("adt");
        fail("adt", "2");
        Claim original = read("adt", "3", "same");
        store.recordSuccess(original, List.of());
        assertThat(record(save(), "adt", "3", "same").message().status()).isEqualTo(MessageStatus.DUPLICATE);
        retryLater("adt", "4");
        assertThat(record(save(), "adt", "4", "behind it").message().status()).isEqualTo(MessageStatus.WAITING);
        read("adt", "5", "being written");
        succeed("lab", "6");

        assertThat(statistics.countBySourceSince(Instant.EPOCH)).isEqualTo(new CountsBySource(Map.of(
                "adt", new MessageCounts(2, 1, 1, 1, 3),
                "lab", new MessageCounts(1, 0, 0, 0, 0)), MessageCounts.NONE));
    }

    /** One that nobody has read yet could be from anybody, so it must not look like one from a stranger. */
    @Test
    void tellsAnUnknownSourceFromOneThatHasNotBeenReadYet() {
        save();
        assertThat(statistics.countBySourceSince(Instant.EPOCH)).isEqualTo(NOTHING);

        reject(null);
        assertThat(statistics.countBySourceSince(Instant.EPOCH)).isEqualTo(
                new CountsBySource(Map.of(), new MessageCounts(0, 1, 0, 0, 0)));
    }

    @Test
    void leavesOutWhatArrivedBefore() {
        Instant start = statistics.now().minus(Duration.ofHours(24));
        arrivedAt(start, succeed("adt", "1"));
        assertThat(statistics.countBySourceSince(start)).isEqualTo(NOTHING);

        arrivedAt(start.plus(1, ChronoUnit.MICROS), succeed("adt", "2"));
        assertThat(statistics.countBySourceSince(start).of("adt")).isEqualTo(new MessageCounts(1, 0, 0, 0, 0));
    }

    @Test
    void describesTheQueue() {
        Instant now = statistics.now();
        arrivedAt(now.minusSeconds(900), succeed("adt", "done"));
        arrivedAt(now.minusSeconds(600), retryLater("adt", "blocked"));
        record(save(), "adt", "blocked", "second");
        record(save(), "adt", "blocked", "third");
        save();

        assertThat(statistics.findQueueState(GRACE)).isEqualTo(new QueueState(1, 1, 2, 0, now.minusSeconds(600)));
    }

    /** Those that wait are due all the time, so they must not look forgotten. Only the first one is. */
    @Test
    void countsAsOverdueOnlyWhatNothingHoldsUp() {
        UUID first = retryLater("adt", "blocked");
        UUID second = record(save(), "adt", "blocked", "second").message().id();
        UUID withoutPatient = save().messageId();
        dueSince(Duration.ofMinutes(6), second);
        assertThat(statistics.findQueueState(GRACE).overdue()).as("held up by a retry that is not due").isZero();

        dueSince(Duration.ofMinutes(4), first);
        assertThat(statistics.findQueueState(GRACE).overdue()).as("within the grace").isZero();

        dueSince(Duration.ofMinutes(6), first);
        assertThat(statistics.findQueueState(GRACE).overdue()).isEqualTo(1);

        dueSince(Duration.ofMinutes(6), withoutPatient);
        assertThat(statistics.findQueueState(GRACE).overdue()).isEqualTo(2);
    }

    /** A merge is in the queues of two patients, so either of them can hold it up, and it holds up both. */
    @Test
    void countsAMergeInTheQueuesOfBothPatients() {
        UUID ofRetired = retryLater("adt", "retired");
        Claim claim = save();
        UUID merge = store.recordReading(claim, MessageType.PATIENT_MERGE, "adt", "merge",
                new PatientWrites("surviving", List.of("merge retired"), null, "retired"), List.of()).message().id();
        UUID ofSurviving = record(save(), "adt", "surviving", "later").message().id();
        List.of(merge, ofSurviving).forEach(message -> dueSince(Duration.ofMinutes(6), message));

        assertThat(statistics.findQueueState(GRACE)).extracting(QueueState::waiting, QueueState::overdue)
                .containsExactly(2, 0);

        jdbc.sql("update inbound_message set status = 'SUCCEEDED', due_at = null where id = :id")
                .param("id", ofRetired).update();
        assertThat(statistics.findQueueState(GRACE).overdue()).as("the merge, but not what waits for it").isEqualTo(1);
    }

    private static Claim save() {
        return store.save("x".getBytes(StandardCharsets.UTF_8), LEASE);
    }

    private static Reading record(Claim claim, String source, String patient, String controlId) {
        return store.recordReading(claim, MessageType.ADMISSION, source, controlId,
                new PatientWrites(patient, List.of("patient"), null), List.of());
    }

    /** A message that is being written. */
    private static Claim read(String source, String patient, String controlId) {
        Claim claim = save();
        assertThat(record(claim, source, patient, controlId).message().status()).isEqualTo(MessageStatus.RECEIVED);
        return claim;
    }

    private static UUID succeed(String source, String patient) {
        return store.recordSuccess(read(source, patient, UUID.randomUUID().toString()), List.of()).id();
    }

    private static UUID fail(String source, String patient) {
        return store.recordFailure(read(source, patient, UUID.randomUUID().toString()), false, "test", List.of()).id();
    }

    private static UUID retryLater(String source, String patient) {
        return store.recordRetry(read(source, patient, UUID.randomUUID().toString()), Duration.ofHours(1), "test",
                List.of()).id();
    }

    private static UUID reject(String source) {
        return store.recordReading(save(), null, source, UUID.randomUUID().toString(), null,
                List.of(MessageIssue.error(Code.UNREADABLE, "MSH", "test"))).message().id();
    }

    private static void arrivedAt(Instant time, UUID message) {
        jdbc.sql("update inbound_message set received_at = :time where id = :id")
                .param("time", time.atOffset(ZoneOffset.UTC)).param("id", message).update();
    }

    private static void dueSince(Duration time, UUID message) {
        jdbc.sql("update inbound_message set due_at = now() - :millis * interval '1 millisecond' where id = :id")
                .param("millis", time.toMillis()).param("id", message).update();
    }
}
