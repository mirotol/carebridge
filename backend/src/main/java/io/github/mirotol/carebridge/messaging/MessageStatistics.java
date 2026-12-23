package io.github.mirotol.carebridge.messaging;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Numbers about the messages, for whoever watches over CareBridge. They name sources and nothing else, so there is no
 * patient data in them.
 *
 * <p>Each answer is a moment of its own. Two that are asked for one after the other can differ by a message that
 * arrived in between.
 */
@Repository
public class MessageStatistics {

    private final JdbcClient jdbc;

    MessageStatistics(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The database's clock, which also says when a message was received. */
    public Instant now() {
        return jdbc.sql("select now()").query(OffsetDateTime.class).single().toInstant();
    }

    /** When the newest message of a source arrived, whatever became of it. Nothing if there has never been one. */
    public Optional<Instant> findLastReceivedAt(String source) {
        return jdbc.sql("""
                        select received_at from inbound_message
                        where source = :source
                        order by received_at desc
                        limit 1
                        """)
                .param("source", source)
                .query(OffsetDateTime.class).optional()
                .map(OffsetDateTime::toInstant);
    }

    /** The messages that arrived after a moment. */
    public CountsBySource countBySourceSince(Instant start) {
        var counts = new HashMap<String, MessageCounts>();
        jdbc.sql("""
                        select source,
                               count(*) filter (where status = 'SUCCEEDED') as succeeded,
                               count(*) filter (where status = 'REJECTED')  as rejected,
                               count(*) filter (where status = 'FAILED')    as failed,
                               count(*) filter (where status = 'DUPLICATE') as repeated,
                               count(*) filter (where due_at is not null)   as unfinished
                        from inbound_message
                        where received_at > :start and (source is not null or due_at is null)
                        group by source
                        """)
                .param("start", start.atOffset(ZoneOffset.UTC))
                .query(row -> {
                    counts.put(row.getString("source"), new MessageCounts(row.getInt("succeeded"),
                            row.getInt("rejected"), row.getInt("failed"), row.getInt("repeated"),
                            row.getInt("unfinished")));
                });
        MessageCounts unknown = counts.remove(null);
        return new CountsBySource(counts, unknown == null ? MessageCounts.NONE : unknown);
    }

    /**
     * @param grace how long a message may be due before it counts as overdue. While an attempt runs, a message is not
     *              due before its lease ends
     */
    public QueueState findQueueState(Duration grace) {
        // A message is held up by one with an earlier place in the queue of one of its patients, as in
        // MessageStore.claimDue. Here all unfinished ones are looked at together, which stays fast after a long outage.
        return jdbc.sql("""
                        with unfinished as (
                            select status, received_at, due_at, patient_key, second_patient_key, patient_order
                            from inbound_message
                            where due_at is not null
                        ), first_in_queue as (
                            select key, min(patient_order) as place
                            from unfinished, unnest(array[patient_key, second_patient_key]) key
                            where key is not null
                            group by key
                        )
                        select count(*) filter (where status = 'RECEIVED')      as reading,
                               count(*) filter (where status = 'RETRY_PENDING') as retrying,
                               count(*) filter (where status = 'WAITING')       as waiting,
                               count(*) filter (
                                   where due_at < now() - :grace * interval '1 millisecond'
                                     and (one.place < patient_order) is not true
                                     and (other.place < patient_order) is not true) as overdue,
                               min(received_at) as oldest
                        from unfinished
                        left join first_in_queue one on one.key = patient_key
                        left join first_in_queue other on other.key = second_patient_key
                        """)
                .param("grace", grace.toMillis())
                .query(MessageStatistics::toQueueState)
                .single();
    }

    private static QueueState toQueueState(ResultSet row, int rowNumber) throws SQLException {
        OffsetDateTime oldest = row.getObject("oldest", OffsetDateTime.class);
        return new QueueState(row.getInt("reading"), row.getInt("retrying"), row.getInt("waiting"),
                row.getInt("overdue"), oldest == null ? null : oldest.toInstant());
    }
}
