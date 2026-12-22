package io.github.mirotol.carebridge.messaging;

import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The messages for one patient: which of them has to wait, and which is too old to be written. The answers hold
 * only as long as the caller keeps the {@link #lock}. A merge is in the queues of two patients, until it succeeds and
 * makes one queue of them.
 *
 * <p>There are two orders. The place in the queue ({@code patient_order}) says who is written first. Which of two
 * messages is newer is another question, and {@link #IS_NEWER} answers it.
 */
final class PatientQueue {

    /**
     * Whether {@code other} and {@code message} have a patient in common. Not true if one of them has never been read.
     */
    static final String SAME_PATIENT = """
            (other.patient_key = any (array[message.patient_key, message.second_patient_key])
             or other.second_patient_key = any (array[message.patient_key, message.second_patient_key]))""";

    /**
     * Whether two messages for the same patient could spoil each other's work. A merge moves everything that a patient
     * has, so it does not matter what the other message writes.
     */
    private static final String IN_CONFLICT = """
            (other.writes && message.writes
             or other.second_patient_key is not null or message.second_patient_key is not null)""";

    /**
     * Whether {@code other} is newer than {@code message}. The sender's clock decides if both messages come from
     * the same source and one was certainly recorded first. {@code <<} and {@code >>} are true only for ranges that
     * do not overlap, and null if a time is not known. In every other case the order of arrival decides.
     *
     * <p>The two can contradict each other among three messages: B is newer than A by arrival, C is newer than B by
     * arrival, and A is newer than C by the clock. So a single newer message has to be enough to leave something
     * out. The worst that can happen is then that too little is written, and never that older data wins.
     */
    private static final String IS_NEWER = """
            case when other.source = message.source and other.recorded_at >> message.recorded_at then true
                 when other.source = message.source and other.recorded_at << message.recorded_at then false
                 else (other.received_at, other.id) > (message.received_at, message.id) end""";

    private record Place(UUID message, long order) {
    }

    private final JdbcClient jdbc;
    private final RetiredPatients retired;

    PatientQueue(JdbcClient jdbc, RetiredPatients retired) {
        this.jdbc = jdbc;
        this.retired = retired;
    }

    /**
     * Locks the patients of a message that is being read, until the transaction ends.
     *
     * @return the same, but with the current record numbers. They stay current as long as the lock is held
     */
    PatientWrites lock(PatientWrites writes) {
        retired.lockShared();
        var current = new PatientWrites(retired.currentKey(writes.patientKey()), writes.keys(), writes.recordedAt(),
                writes.retiredKey() == null ? null : retired.currentKey(writes.retiredKey()));
        lock(Stream.of(current.patientKey(), current.retiredKey()));
        return current;
    }

    /** Locks the patients of a message until the transaction ends. There are none if it has never been read. */
    void lock(UUID id) {
        retired.lockShared();
        jdbc.sql("select patient_key, second_patient_key from inbound_message where id = :id")
                .param("id", id)
                .query((row, rowNumber) -> Stream.of(row.getString("patient_key"), row.getString("second_patient_key")))
                .list().forEach(this::lock);
    }

    /**
     * Always in the same order, so that two transactions with the same two patients cannot block each other. Two
     * patients may share a lock by accident, which only costs time.
     */
    private void lock(Stream<String> patientKeys) {
        patientKeys.filter(Objects::nonNull)
                .map(key -> UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).getMostSignificantBits())
                .sorted()
                .forEach(lock -> jdbc.sql("select pg_advisory_xact_lock(:lock)")
                        .param("lock", lock).query((row, rowNumber) -> true).single());
    }

    boolean hasEarlierUnfinished(UUID id) {
        return existsForSamePatient(id, "other.patient_order < message.patient_order and other.due_at is not null");
    }

    /**
     * What the message writes, and whether a newer message has written it. Empty if the message has never been read.
     *
     * <p>A newer message also counts if it left the part out itself. Then something even newer has written it, or it
     * was the end of a visit that has been cancelled.
     */
    Map<String, Boolean> overtakenParts(UUID id) {
        var parts = new HashMap<String, Boolean>();
        jdbc.sql("""
                        select part, exists (
                            select 1 from inbound_message other
                            where %s and other.id <> message.id
                              and part = any (other.writes)
                              and other.status = 'SUCCEEDED'
                              and %s) as overtaken
                        from inbound_message message, unnest(message.writes) part
                        where message.id = :id
                        """.formatted(SAME_PATIENT, IS_NEWER))
                .param("id", id)
                .query(row -> {
                    parts.put(row.getString("part"), row.getBoolean("overtaken"));
                });
        return parts;
    }

    /** Whether a message that arrived later and writes the same has been used, or is going to be. */
    boolean hasNewerArrival(UUID id) {
        return existsForSamePatient(id, """
                other.writes && message.writes
                and other.received_at > message.received_at
                and (other.status = 'SUCCEEDED' or other.due_at is not null)""");
    }

    /**
     * Whether a restart would get in the way of another message that writes the same, or of a merge. It would if a
     * newer one is not finished and has its place before this one, because it would be written first. It also would if
     * one is being written that has its place behind this one, because neither of them would wait for the other. One
     * that is only waiting behind this one is no problem.
     */
    boolean wouldDisturbAnother(UUID id) {
        return existsForSamePatient(id, """
                %s
                and (other.due_at is not null and other.patient_order < message.patient_order and %s
                     or other.due_at > now() and other.patient_order > message.patient_order and exists (
                         select 1 from processing_attempt running
                         where running.message_id = other.id and running.number = other.attempt
                           and running.finished_at is null))""".formatted(IN_CONFLICT, IS_NEWER));
    }

    /**
     * Gives the finished messages that arrived later a place behind this one, in the order that they had. They
     * were read first, so after a restart they would otherwise be written before this one, which could then undo
     * them. Those that are not finished stay where they are, because this one may need what they write.
     *
     * <p>A failed merge is in two queues, so somebody with the lock on its other patient may be moving it too. The rows
     * are therefore locked in the order of their IDs, which never changes, and sorted afterwards.
     */
    void moveNewerArrivalsBehind(UUID id) {
        jdbc.sql("""
                        select other.id, other.patient_order from inbound_message message
                        join inbound_message other on %s
                        where message.id = :id and other.received_at > message.received_at and other.due_at is null
                        order by other.id
                        for update of other
                        """.formatted(SAME_PATIENT))
                .param("id", id)
                .query((row, rowNumber) -> new Place(row.getObject("id", UUID.class), row.getLong("patient_order")))
                .list().stream()
                .sorted(Comparator.comparingLong(Place::order))
                .forEach(other -> jdbc.sql("""
                                update inbound_message set patient_order = nextval('inbound_message_patient_order')
                                where id = :id
                                """)
                        .param("id", other.message()).update());
    }

    boolean isMerge(UUID id) {
        return jdbc.sql("select second_patient_key is not null from inbound_message where id = :id")
                .param("id", id).query(Boolean.class).single();
    }

    /**
     * Retires the second record number of a merge, and moves its messages into the queue of the first. They keep their
     * places, because one sequence gives the places for all patients. The caller must hold
     * {@link RetiredPatients#lockAlone}, which locks both patients and everybody else.
     */
    void joinPatientsOf(UUID merge) {
        jdbc.sql("select patient_key, second_patient_key from inbound_message where id = :id")
                .param("id", merge)
                .query((row, rowNumber) -> List.of(row.getString("patient_key"), row.getString("second_patient_key")))
                .list().stream()
                // Otherwise an earlier merge has done it already.
                .filter(patients -> !patients.getFirst().equals(patients.getLast()))
                .forEach(patients -> join(patients.getFirst(), patients.getLast()));
    }

    private void join(String survivingKey, String retiredKey) {
        retired.retire(retiredKey, survivingKey);
        for (String column : List.of("patient_key", "second_patient_key")) {
            jdbc.sql("update inbound_message set %1$s = :surviving where %1$s = :retired".formatted(column))
                    .param("surviving", survivingKey).param("retired", retiredKey).update();
        }
    }

    private boolean existsForSamePatient(UUID id, String condition) {
        return jdbc.sql("""
                        select exists (
                            select 1 from inbound_message message
                            join inbound_message other on %s
                            where message.id = :id and other.id <> message.id and (%s))
                        """.formatted(SAME_PATIENT, condition))
                .param("id", id).query(Boolean.class).single();
    }
}
