package io.github.mirotol.carebridge.messaging;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionOperations;

import io.github.mirotol.carebridge.messaging.ProcessingAttempt.Outcome;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class MessageStore {

    private static final String COLUMNS = "id, status, received_at, source, control_id, duplicate_of, issues";

    private static final MessageIssue REUSED_CONTROL_ID = MessageIssue.error(
            MessageIssue.Code.REUSED_CONTROL_ID, "MSH-10",
            "An earlier message from this source has the same control ID but other content");

    /** The message that used a control ID first, compared with a later one. */
    private record Original(UUID id, boolean sameContent) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;
    /** Keeps a message and its attempts in step: both change, or neither does. */
    private final TransactionOperations transaction;

    MessageStore(JdbcClient jdbc, JsonMapper json, TransactionOperations transaction) {
        this.jdbc = jdbc;
        this.json = json;
        this.transaction = transaction;
    }

    /**
     * Saves the payload byte for byte and claims it for the first attempt to process it. Once this
     * returns, the message survives a crash.
     */
    public Claim save(byte[] payload, Duration lease) {
        return transaction.execute(status -> {
            UUID id = jdbc.sql("""
                            insert into inbound_message (payload, due_at)
                            values (:payload, now() + :lease * interval '1 millisecond')
                            returning id
                            """)
                    .param("payload", payload)
                    .param("lease", lease.toMillis())
                    .query(UUID.class)
                    .single();
            return startAttempt(new Claim(id, 1, payload));
        });
    }

    /**
     * Claims the message that has been due for the longest time, if there is one. Several callers may do
     * this at once: each of them gets another message.
     */
    public Optional<Claim> claimDue(Duration lease) {
        return transaction.execute(status -> jdbc.sql("""
                        select id, attempt, payload
                        from inbound_message
                        where due_at <= now()
                        order by due_at
                        limit 1
                        for update skip locked
                        """)
                .query((row, rowNumber) -> new Claim(
                        row.getObject("id", UUID.class), row.getInt("attempt") + 1, row.getBytes("payload")))
                .optional()
                .map(claim -> {
                    jdbc.sql("""
                                    update inbound_message
                                    set attempt = :attempt, due_at = now() + :lease * interval '1 millisecond'
                                    where id = :id
                                    """)
                            .param("attempt", claim.attempt())
                            .param("lease", lease.toMillis())
                            .param("id", claim.messageId())
                            .update();
                    return startAttempt(claim);
                }));
    }

    /**
     * Records what reading the message showed. The message becomes REJECTED if any issue is
     * an error. If its source has already used the control ID, it becomes DUPLICATE when the content
     * is the same, and REJECTED when it is not. Otherwise, it still has to be processed.
     *
     * @throws ClaimLostException if a newer attempt has replaced this one, as for every result
     */
    public InboundMessage recordReading(Claim claim, String source, String controlId, List<MessageIssue> issues) {
        boolean rejected = issues.stream().anyMatch(MessageIssue::isError);
        try {
            return transaction.execute(status -> {
                if (rejected) {
                    finishAttempt(claim, Outcome.REJECTED, null);
                }
                return change(claim, """
                                update inbound_message
                                set status = case when :rejected then 'REJECTED' else status end,
                                    due_at = case when :rejected then null else due_at end,
                                    source = :source, control_id = :controlId, issues = cast(:issues as jsonb)
                                """)
                        .param("rejected", rejected)
                        .param("source", source)
                        .param("controlId", controlId)
                        .param("issues", json.writeValueAsString(issues))
                        .query(this::toMessage)
                        .optional()
                        .orElseThrow(() -> new ClaimLostException(claim));
            });
        } catch (DuplicateKeyException e) {
            // PostgreSQL refuses further statements in a failed transaction, so this needs its own.
            return transaction.execute(status -> recordRepeat(claim, source, controlId, issues));
        }
    }

    /** Records that the message has been written to the FHIR server. */
    public InboundMessage recordSuccess(Claim claim, List<MessageIssue> issues) {
        return finish(claim, MessageStatus.SUCCEEDED, null, issues, Outcome.SUCCEEDED, null);
    }

    /** Records that the message turned out to be unusable after it had been read. */
    public InboundMessage recordRejection(Claim claim, List<MessageIssue> issues) {
        return finish(claim, MessageStatus.REJECTED, null, issues, Outcome.REJECTED, null);
    }

    /**
     * Records a failure that may pass, and makes the message due again after a while.
     *
     * @param reason for the person who investigates. It must never contain patient data.
     */
    public InboundMessage recordRetry(Claim claim, Duration wait, String reason, List<MessageIssue> issues) {
        return finish(claim, MessageStatus.RETRY_PENDING, wait, issues, Outcome.TEMPORARY_FAILURE, reason);
    }

    /**
     * Records a failure after which nobody tries again.
     *
     * @param temporary whether it could have passed, if we had gone on trying
     * @param reason    for the person who investigates. It must never contain patient data.
     */
    public InboundMessage recordFailure(Claim claim, boolean temporary, String reason, List<MessageIssue> issues) {
        return finish(claim, MessageStatus.FAILED, null, issues,
                temporary ? Outcome.TEMPORARY_FAILURE : Outcome.PERMANENT_FAILURE, reason);
    }

    /** Every attempt to process a message, oldest first. */
    public List<ProcessingAttempt> findAttempts(UUID id) {
        return jdbc.sql("""
                        select number, started_at, finished_at, outcome, reason
                        from processing_attempt
                        where message_id = :id
                        order by number
                        """)
                .param("id", id)
                .query(MessageStore::toAttempt)
                .list();
    }

    private Claim startAttempt(Claim claim) {
        jdbc.sql("insert into processing_attempt (message_id, number) values (:id, :attempt)")
                .param("id", claim.messageId())
                .param("attempt", claim.attempt())
                .update();
        return claim;
    }

    /** @param wait how long until the message is due again, or null if it is finished */
    private InboundMessage finish(Claim claim, MessageStatus status, Duration wait, List<MessageIssue> issues,
            Outcome outcome, String reason) {
        return transaction.execute(transactionStatus -> {
            finishAttempt(claim, outcome, reason);
            return change(claim, """
                            update inbound_message
                            set status = :status, issues = cast(:issues as jsonb),
                                due_at = now() + cast(:wait as bigint) * interval '1 millisecond'
                            """)
                    .param("status", status.name())
                    .param("issues", json.writeValueAsString(issues))
                    .param("wait", wait == null ? null : wait.toMillis())
                    .query(this::toMessage)
                    .optional()
                    .orElseThrow(() -> new ClaimLostException(claim));
        });
    }

    private void finishAttempt(Claim claim, Outcome outcome, String reason) {
        jdbc.sql("""
                        update processing_attempt
                        set finished_at = now(), outcome = :outcome, reason = :reason
                        where message_id = :id and number = :attempt
                        """)
                .param("outcome", outcome.name())
                .param("reason", reason)
                .param("id", claim.messageId())
                .param("attempt", claim.attempt())
                .update();
    }

    /** Completes an update so that it changes nothing if a newer attempt has replaced this one. */
    private JdbcClient.StatementSpec change(Claim claim, String update) {
        return jdbc.sql(update + " where id = :id and attempt = :attempt returning " + COLUMNS)
                .param("id", claim.messageId())
                .param("attempt", claim.attempt());
    }

    public Optional<InboundMessage> find(UUID id) {
        return jdbc.sql("select " + COLUMNS + " from inbound_message where id = :id")
                .param("id", id)
                .query(this::toMessage)
                .optional();
    }

    private InboundMessage recordRepeat(Claim claim, String source, String controlId, List<MessageIssue> issues) {
        Original original = jdbc.sql("""
                        select original.id, original.payload = repeat.payload as same_content
                        from inbound_message original, inbound_message repeat
                        where original.source = :source
                          and original.control_id = :controlId
                          and original.duplicate_of is null
                          and repeat.id = :id
                        """)
                .param("source", source)
                .param("controlId", controlId)
                .param("id", claim.messageId())
                .query((row, rowNumber) ->
                        new Original(row.getObject("id", UUID.class), row.getBoolean("same_content")))
                .single();
        finishAttempt(claim, original.sameContent() ? Outcome.DUPLICATE : Outcome.REJECTED, null);
        // What is wrong with a duplicate is already recorded with the original.
        List<MessageIssue> repeatIssues = original.sameContent() ? List.of()
                : Stream.concat(issues.stream(), Stream.of(REUSED_CONTROL_ID)).toList();
        return change(claim, """
                        update inbound_message
                        set status = :status, due_at = null, source = :source, control_id = :controlId,
                            duplicate_of = :original, issues = cast(:issues as jsonb)
                        """)
                .param("status", (original.sameContent() ? MessageStatus.DUPLICATE : MessageStatus.REJECTED).name())
                .param("source", source)
                .param("controlId", controlId)
                .param("original", original.id())
                .param("issues", json.writeValueAsString(repeatIssues))
                .query(this::toMessage)
                .optional()
                .orElseThrow(() -> new ClaimLostException(claim));
    }

    private static ProcessingAttempt toAttempt(ResultSet row, int rowNumber) throws SQLException {
        OffsetDateTime finishedAt = row.getObject("finished_at", OffsetDateTime.class);
        String outcome = row.getString("outcome");
        return new ProcessingAttempt(
                row.getInt("number"),
                row.getObject("started_at", OffsetDateTime.class).toInstant(),
                finishedAt == null ? null : finishedAt.toInstant(),
                outcome == null ? null : Outcome.valueOf(outcome),
                row.getString("reason"));
    }

    private InboundMessage toMessage(ResultSet row, int rowNumber) throws SQLException {
        return new InboundMessage(
                row.getObject("id", UUID.class),
                MessageStatus.valueOf(row.getString("status")),
                row.getObject("received_at", OffsetDateTime.class).toInstant(),
                row.getString("source"),
                row.getString("control_id"),
                row.getObject("duplicate_of", UUID.class),
                List.of(json.readValue(row.getString("issues"), MessageIssue[].class)));
    }
}
