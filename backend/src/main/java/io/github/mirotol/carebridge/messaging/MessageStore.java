package io.github.mirotol.carebridge.messaging;

import java.sql.ResultSet;
import java.sql.SQLException;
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
     * Saves the payload byte for byte and starts the first attempt to process it. Once this returns,
     * the message survives a crash.
     */
    public InboundMessage save(byte[] payload) {
        return transaction.execute(status -> {
            InboundMessage message = jdbc
                    .sql("insert into inbound_message (payload) values (:payload) returning " + COLUMNS)
                    .param("payload", payload)
                    .query(this::toMessage)
                    .single();
            jdbc.sql("insert into processing_attempt (message_id, number) values (:id, 1)")
                    .param("id", message.id())
                    .update();
            return message;
        });
    }

    /**
     * Records what reading the message showed. The message becomes REJECTED if any issue is
     * an error. If its source has already used the control ID, it becomes DUPLICATE when the content
     * is the same, and REJECTED when it is not.
     */
    public InboundMessage recordReading(UUID id, String source, String controlId, List<MessageIssue> issues) {
        boolean rejected = issues.stream().anyMatch(MessageIssue::isError);
        try {
            return transaction.execute(status -> {
                if (rejected) {
                    finishAttempt(id, Outcome.REJECTED, null);
                }
                return jdbc.sql("""
                                update inbound_message
                                set status = :status, source = :source, control_id = :controlId,
                                    issues = cast(:issues as jsonb)
                                where id = :id
                                returning\s""" + COLUMNS)
                        .param("status", (rejected ? MessageStatus.REJECTED : MessageStatus.RECEIVED).name())
                        .param("source", source)
                        .param("controlId", controlId)
                        .param("issues", json.writeValueAsString(issues))
                        .param("id", id)
                        .query(this::toMessage)
                        .single();
            });
        } catch (DuplicateKeyException e) {
            // PostgreSQL refuses further statements in a failed transaction, so this needs its own.
            return transaction.execute(status -> recordRepeat(id, source, controlId, issues));
        }
    }

    /** Records that the message has been written to the FHIR server. */
    public InboundMessage recordSuccess(UUID id, List<MessageIssue> issues) {
        return finish(id, MessageStatus.SUCCEEDED, issues, Outcome.SUCCEEDED, null);
    }

    /** Records that the message turned out to be unusable after it had been read. */
    public InboundMessage recordRejection(UUID id, List<MessageIssue> issues) {
        return finish(id, MessageStatus.REJECTED, issues, Outcome.REJECTED, null);
    }

    /**
     * Records a failure that is not the fault of the message.
     *
     * @param temporary whether the same attempt may succeed later, without anybody changing anything
     * @param reason    for the person who investigates. It must never contain patient data.
     */
    public InboundMessage recordFailure(UUID id, boolean temporary, String reason, List<MessageIssue> issues) {
        return finish(id, MessageStatus.FAILED, issues,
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

    private InboundMessage finish(
            UUID id, MessageStatus status, List<MessageIssue> issues, Outcome outcome, String reason) {
        return transaction.execute(transactionStatus -> {
            finishAttempt(id, outcome, reason);
            return update(id, status, issues);
        });
    }

    private void finishAttempt(UUID id, Outcome outcome, String reason) {
        jdbc.sql("""
                        update processing_attempt
                        set finished_at = now(), outcome = :outcome, reason = :reason
                        where message_id = :id and finished_at is null
                        """)
                .param("outcome", outcome.name())
                .param("reason", reason)
                .param("id", id)
                .update();
    }

    private InboundMessage update(UUID id, MessageStatus status, List<MessageIssue> issues) {
        return jdbc.sql("""
                        update inbound_message
                        set status = :status, issues = cast(:issues as jsonb)
                        where id = :id
                        returning\s""" + COLUMNS)
                .param("status", status.name())
                .param("issues", json.writeValueAsString(issues))
                .param("id", id)
                .query(this::toMessage)
                .single();
    }

    public Optional<InboundMessage> find(UUID id) {
        return jdbc.sql("select " + COLUMNS + " from inbound_message where id = :id")
                .param("id", id)
                .query(this::toMessage)
                .optional();
    }

    private InboundMessage recordRepeat(UUID id, String source, String controlId, List<MessageIssue> issues) {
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
                .param("id", id)
                .query((row, rowNumber) ->
                        new Original(row.getObject("id", UUID.class), row.getBoolean("same_content")))
                .single();
        finishAttempt(id, original.sameContent() ? Outcome.DUPLICATE : Outcome.REJECTED, null);
        // What is wrong with a duplicate is already recorded with the original.
        List<MessageIssue> repeatIssues = original.sameContent() ? List.of()
                : Stream.concat(issues.stream(), Stream.of(REUSED_CONTROL_ID)).toList();
        return jdbc.sql("""
                        update inbound_message
                        set status = :status, source = :source, control_id = :controlId,
                            duplicate_of = :original, issues = cast(:issues as jsonb)
                        where id = :id
                        returning\s""" + COLUMNS)
                .param("status", (original.sameContent() ? MessageStatus.DUPLICATE : MessageStatus.REJECTED).name())
                .param("source", source)
                .param("controlId", controlId)
                .param("original", original.id())
                .param("issues", json.writeValueAsString(repeatIssues))
                .param("id", id)
                .query(this::toMessage)
                .single();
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
