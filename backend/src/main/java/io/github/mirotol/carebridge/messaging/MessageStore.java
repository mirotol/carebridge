package io.github.mirotol.carebridge.messaging;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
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

    private static final String COLUMNS = "id, status, received_at, type, source, control_id, duplicate_of, issues";

    private static final MessageIssue REUSED_CONTROL_ID = MessageIssue.error(
            MessageIssue.Code.REUSED_CONTROL_ID, "MSH-10",
            "An earlier message from this source has the same control ID but other content");

    private static final String WRITES_THE_SAME = "It is another admission, or it has results for the same order";
    private static final String SUPERSEDED =
            "A newer message for the same patient has been used already. " + WRITES_THE_SAME;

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
            return startAttempt(new Claim(id, 1, 0, payload));
        });
    }

    /**
     * Claims the message that has been due for the longest time, if there is one. Several callers may do
     * this at once: each of them gets another message. Skips messages that would have to wait for an
     * earlier one, which saves a pointless attempt. {@link #recordReading} is what enforces the order.
     */
    public Optional<Claim> claimDue(Duration lease) {
        return transaction.execute(status -> jdbc.sql("""
                        select id, attempt, attempts_before_restart, payload
                        from inbound_message message
                        where due_at <= now()
                          and not exists (select 1 from inbound_message earlier
                                          where earlier.patient_key = message.patient_key
                                            and earlier.patient_order < message.patient_order
                                            and earlier.due_at is not null)
                        order by due_at
                        limit 1
                        for update of message skip locked
                        """)
                .query((row, rowNumber) -> new Claim(
                        row.getObject("id", UUID.class), row.getInt("attempt") + 1,
                        row.getInt("attempts_before_restart"), row.getBytes("payload")))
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
     * Claims a message that CareBridge has given up on, and lets it have all its attempts once more.
     * Returns nothing if there is no such message.
     *
     * @throws RestartRefusedException if it has not failed, or if it could undo a newer message
     */
    public Optional<Claim> claimForRestart(UUID id, Duration lease) {
        return transaction.execute(status -> {
            findPatientKey(id).ifPresent(this::lockPatient);
            Optional<InboundMessage> message = find(id);
            if (message.isEmpty()) {
                return Optional.empty();
            }
            if (message.get().status() != MessageStatus.FAILED) {
                throw new RestartRefusedException("Only a message with the status FAILED can be retried");
            }
            if (hasNewerInUse(id)) {
                throw new RestartRefusedException("A newer message for the same patient has been used already, or is "
                        + "being processed now. " + WRITES_THE_SAME);
            }
            return jdbc.sql("""
                            update inbound_message
                            set status = 'RETRY_PENDING', attempts_before_restart = attempt, attempt = attempt + 1,
                                due_at = now() + :lease * interval '1 millisecond'
                            where id = :id and status = 'FAILED'
                            returning attempt, attempts_before_restart, payload
                            """)
                    .param("lease", lease.toMillis())
                    .param("id", id)
                    .query((row, rowNumber) -> new Claim(id, row.getInt("attempt"),
                            row.getInt("attempts_before_restart"), row.getBytes("payload")))
                    .optional()
                    .map(this::startAttempt);
        });
    }

    /**
     * Records what reading the message showed. The message becomes REJECTED if any issue is
     * an error. If its source has already used the control ID, it becomes DUPLICATE when the content
     * is the same, and REJECTED when it is not. It becomes WAITING if an earlier message for the same
     * patient is not finished. Otherwise, it can be written now.
     *
     * @param type       null if the message does not say, or if CareBridge does not support it
     * @param patientKey identifies the patient, or null if the message is rejected
     * @param writes     what the message writes for that patient, at least one key if it is not rejected. Two
     *                   messages that share a key could undo each other. Patient data, like the patient key
     * @throws ClaimLostException if a newer attempt has replaced this one, as for every result
     */
    public InboundMessage recordReading(Claim claim, MessageType type, String source, String controlId,
            String patientKey, Collection<String> writes, List<MessageIssue> issues) {
        try {
            return transaction.execute(status -> issues.stream().anyMatch(MessageIssue::isError)
                    ? recordUnusable(claim, type, source, controlId, issues)
                    : recordUsable(claim, type, source, controlId, patientKey, writes, issues));
        } catch (DuplicateKeyException e) {
            // PostgreSQL refuses further statements in a failed transaction, so this needs its own.
            return transaction.execute(status -> recordRepeat(claim, type, source, controlId, issues));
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

    /**
     * The newest messages, or those that follow a cursor.
     *
     * @param statuses     the statuses to include. If there are none, every status is included.
     * @param withWarnings whether to leave out messages without a warning
     * @param after        where an earlier page ended, or null to start with the newest message
     */
    public MessagePage findPage(
            Collection<MessageStatus> statuses, boolean withWarnings, MessageCursor after, int size) {
        var conditions = new ArrayList<String>();
        var parameters = new HashMap<String, Object>();
        if (!statuses.isEmpty()) {
            conditions.add("status in (:statuses)");
            parameters.put("statuses", statuses.stream().map(MessageStatus::name).toList());
        }
        if (withWarnings) {
            conditions.add("issues @> '[{\"severity\": \"WARNING\"}]'");
        }
        if (after != null) {
            conditions.add("(received_at, id) < (:receivedAt, :id)");
            parameters.put("receivedAt", after.receivedAt().atOffset(ZoneOffset.UTC));
            parameters.put("id", after.id());
        }
        String where = conditions.isEmpty() ? "" : " where " + String.join(" and ", conditions);
        // One more than asked for shows whether there is another page.
        List<InboundMessage> found = jdbc.sql("select " + COLUMNS + " from inbound_message" + where
                        + " order by received_at desc, id desc limit :limit")
                .params(parameters)
                .param("limit", size + 1)
                .query(this::toMessage)
                .list();
        if (found.size() <= size) {
            return new MessagePage(found, null);
        }
        InboundMessage last = found.get(size - 1);
        return new MessagePage(found.subList(0, size), new MessageCursor(last.receivedAt(), last.id()).toString());
    }

    /** The bytes exactly as received. They contain patient data, so they must not reach a log. */
    public Optional<byte[]> findPayload(UUID id) {
        return jdbc.sql("select payload from inbound_message where id = :id")
                .param("id", id).query(byte[].class).optional();
    }

    /**
     * The patient as given to {@link #recordReading}. Returns nothing if the message was rejected while it was
     * read, if it repeats a control ID, or if it does not exist. Patient data, so it must not reach a log.
     */
    public Optional<String> findPatientKey(UUID id) {
        return jdbc.sql("select patient_key from inbound_message where id = :id and patient_key is not null")
                .param("id", id).query(String.class).optional();
    }

    private InboundMessage recordUnusable(
            Claim claim, MessageType type, String source, String controlId, List<MessageIssue> issues) {
        finishAttempt(claim, Outcome.REJECTED, null);
        return change(claim, """
                        update inbound_message
                        set status = 'REJECTED', due_at = null,
                            type = :type, source = :source, control_id = :controlId, issues = cast(:issues as jsonb)
                        """)
                .param("type", nameOf(type))
                .param("source", source)
                .param("controlId", controlId)
                .param("issues", json.writeValueAsString(issues))
                .query(this::toMessage)
                .optional()
                .orElseThrow(() -> new ClaimLostException(claim));
    }

    /** Decides about the messages for one patient one at a time, so that no two of them miss each other. */
    private InboundMessage recordUsable(Claim claim, MessageType type, String source, String controlId,
            String patientKey, Collection<String> writes, List<MessageIssue> issues) {
        lockPatient(patientKey);
        boolean firstReading = jdbc.sql("select patient_order is null from inbound_message where id = :id")
                .param("id", claim.messageId()).query(Boolean.class).single();
        InboundMessage read = change(claim, """
                        update inbound_message
                        set status = case status when 'WAITING' then 'RECEIVED' else status end,
                            type = :type, source = :source, control_id = :controlId,
                            issues = cast(:issues as jsonb), patient_key = :patientKey, writes = :writes,
                            patient_order = coalesce(patient_order, nextval('inbound_message_patient_order'))
                        """)
                .param("type", nameOf(type))
                .param("source", source)
                .param("controlId", controlId)
                .param("patientKey", patientKey)
                // As an array, which Spring passes on as it is. It would turn a list into several parameters.
                .param("writes", writes.toArray(String[]::new))
                .param("issues", json.writeValueAsString(issues))
                .query(this::toMessage)
                .optional()
                .orElseThrow(() -> new ClaimLostException(claim));
        // An earlier attempt ended before it knew the patient, so later messages could not wait for this one.
        if (firstReading && claim.attempt() > 1) {
            if (hasNewerArrival(claim.messageId())) {
                // Its place is before them, should somebody restart it.
                change(claim, "update inbound_message set patient_order = 0").query(this::toMessage).optional();
                return recordFailure(claim, false, SUPERSEDED, Stream.concat(issues.stream(), Stream.of(
                        MessageIssue.error(MessageIssue.Code.SUPERSEDED, null, SUPERSEDED))).toList());
            }
            moveNewerArrivalsBehind(claim.messageId());
        }
        if (hasEarlierUnfinished(claim.messageId())) {
            return finish(claim, MessageStatus.WAITING, Duration.ZERO, issues, Outcome.POSTPONED, null);
        }
        return read;
    }

    /**
     * Gives the finished messages that arrived later a place behind this one, in the order that they had. They
     * were read first, so they would otherwise count as older, and a restart could not bring back the newest
     * data. Those that are not finished stay where they are, because this one may need what they write.
     */
    private void moveNewerArrivalsBehind(UUID id) {
        List<UUID> newer = jdbc.sql("""
                        select other.id from inbound_message message
                        join inbound_message other on other.patient_key = message.patient_key
                        where message.id = :id and other.received_at > message.received_at and other.due_at is null
                        order by other.patient_order
                        """)
                .param("id", id).query(UUID.class).list();
        newer.forEach(other -> jdbc.sql("""
                        update inbound_message set patient_order = nextval('inbound_message_patient_order')
                        where id = :id
                        """)
                .param("id", other).update());
    }

    /** Until the transaction ends. Two patients may share a lock by accident, which only costs time. */
    private void lockPatient(String patientKey) {
        long lock = UUID.nameUUIDFromBytes(patientKey.getBytes(StandardCharsets.UTF_8)).getMostSignificantBits();
        jdbc.sql("select pg_advisory_xact_lock(:lock)").param("lock", lock).query((row, rowNumber) -> true).single();
    }

    private boolean hasEarlierUnfinished(UUID id) {
        return existsForSamePatient(id, "other.patient_order < message.patient_order and other.due_at is not null");
    }

    /** Whether a message that arrived later and writes the same has been used, or is going to be. */
    private boolean hasNewerArrival(UUID id) {
        return existsForSamePatient(id, """
                other.writes && message.writes
                and other.received_at > message.received_at
                and (other.status = 'SUCCEEDED' or other.due_at is not null)""");
    }

    /**
     * Whether a later message that writes the same has been written, or may be about to be. One that is only
     * waiting does not count, unless its place is before this one. Then it would be written first, and undone.
     */
    private boolean hasNewerInUse(UUID id) {
        return existsForSamePatient(id, """
                other.writes && message.writes
                and (other.patient_order > message.patient_order or other.received_at > message.received_at)
                and (other.status = 'SUCCEEDED'
                     or other.due_at is not null and other.patient_order < message.patient_order
                     or other.due_at > now() and exists (
                         select 1 from processing_attempt running
                         where running.message_id = other.id and running.number = other.attempt
                           and running.finished_at is null))""");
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

    private InboundMessage recordRepeat(
            Claim claim, MessageType type, String source, String controlId, List<MessageIssue> issues) {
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
                        set status = :status, due_at = null,
                            type = :type, source = :source, control_id = :controlId,
                            duplicate_of = :original, issues = cast(:issues as jsonb)
                        """)
                .param("status", (original.sameContent() ? MessageStatus.DUPLICATE : MessageStatus.REJECTED).name())
                .param("type", nameOf(type))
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

    private static String nameOf(MessageType type) {
        return type == null ? null : type.name();
    }

    private InboundMessage toMessage(ResultSet row, int rowNumber) throws SQLException {
        String type = row.getString("type");
        return new InboundMessage(
                row.getObject("id", UUID.class),
                MessageStatus.valueOf(row.getString("status")),
                row.getObject("received_at", OffsetDateTime.class).toInstant(),
                type == null ? null : MessageType.valueOf(type),
                row.getString("source"),
                row.getString("control_id"),
                row.getObject("duplicate_of", UUID.class),
                List.of(json.readValue(row.getString("issues"), MessageIssue[].class)));
    }
}
