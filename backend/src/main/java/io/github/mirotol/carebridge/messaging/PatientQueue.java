package io.github.mirotol.carebridge.messaging;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The messages for one patient: which of them has to wait, and which is too old to be written. The answers hold
 * only as long as the caller keeps the {@link #lock}.
 *
 * <p>There are two orders. The place in the queue ({@code patient_order}) says who is written first. Which of two
 * messages is newer is another question, and {@link #IS_NEWER} answers it.
 */
final class PatientQueue {

    /**
     * Stands for parts that nobody recorded, see migration V11. It matches every part of a message for the same
     * patient that has another key in common with it.
     */
    private static final String UNKNOWN_PART = "*";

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

    private final JdbcClient jdbc;

    PatientQueue(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Until the transaction ends. Two patients may share a lock by accident, which only costs time. */
    void lock(String patientKey) {
        long lock = UUID.nameUUIDFromBytes(patientKey.getBytes(StandardCharsets.UTF_8)).getMostSignificantBits();
        jdbc.sql("select pg_advisory_xact_lock(:lock)").param("lock", lock).query((row, rowNumber) -> true).single();
    }

    boolean hasEarlierUnfinished(UUID id) {
        return existsForSamePatient(id, "other.patient_order < message.patient_order and other.due_at is not null");
    }

    /**
     * What the message writes, and whether a newer message has written it. Empty if the message has never been read.
     *
     * <p>A newer message also counts if it left the part out itself. Then something even newer has written it.
     */
    Map<String, Boolean> overtakenParts(UUID id) {
        var parts = new HashMap<String, Boolean>();
        jdbc.sql("""
                        select part, exists (
                            select 1 from inbound_message other
                            where other.patient_key = message.patient_key and other.id <> message.id
                              and other.writes && message.writes
                              and (part = :unknown or other.writes && array[part, :unknown])
                              and other.status = 'SUCCEEDED'
                              and %s) as overtaken
                        from inbound_message message, unnest(message.writes) part
                        where message.id = :id
                        """.formatted(IS_NEWER))
                .param("id", id)
                .param("unknown", UNKNOWN_PART)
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
     * Whether a restart would get in the way of another message that writes the same. It would if a newer one is not
     * finished and has its place before this one, because it would be written first. It also would if one is being
     * written that has its place behind this one, because neither of them would wait for the other. One that is only
     * waiting behind this one is no problem.
     */
    boolean wouldDisturbAnother(UUID id) {
        return existsForSamePatient(id, """
                other.writes && message.writes
                and (other.due_at is not null and other.patient_order < message.patient_order and %s
                     or other.due_at > now() and other.patient_order > message.patient_order and exists (
                         select 1 from processing_attempt running
                         where running.message_id = other.id and running.number = other.attempt
                           and running.finished_at is null))""".formatted(IS_NEWER));
    }

    /**
     * Gives the finished messages that arrived later a place behind this one, in the order that they had. They
     * were read first, so after a restart they would otherwise be written before this one, which could then undo
     * them. Those that are not finished stay where they are, because this one may need what they write.
     */
    void moveNewerArrivalsBehind(UUID id) {
        jdbc.sql("""
                        select other.id from inbound_message message
                        join inbound_message other on other.patient_key = message.patient_key
                        where message.id = :id and other.received_at > message.received_at and other.due_at is null
                        order by other.patient_order
                        """)
                .param("id", id).query(UUID.class).list()
                .forEach(other -> jdbc.sql("""
                                update inbound_message set patient_order = nextval('inbound_message_patient_order')
                                where id = :id
                                """)
                        .param("id", other).update());
    }

    private boolean existsForSamePatient(UUID id, String condition) {
        return jdbc.sql("""
                        select exists (
                            select 1 from inbound_message message
                            join inbound_message other on other.patient_key = message.patient_key
                            where message.id = :id and other.id <> message.id and (%s))
                        """.formatted(condition))
                .param("id", id).query(Boolean.class).single();
    }
}
