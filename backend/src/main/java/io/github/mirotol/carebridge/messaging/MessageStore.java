package io.github.mirotol.carebridge.messaging;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionOperations;

import io.github.mirotol.carebridge.messaging.MessageFilter.Sender;
import io.github.mirotol.carebridge.messaging.ProcessingAttempt.Outcome;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class MessageStore {

    private static final String COLUMNS =
            "id, status, received_at, type, source, control_id, duplicate_of, issues, sent_by";

    private static final MessageIssue REUSED_CONTROL_ID = MessageIssue.error(
            MessageIssue.Code.REUSED_CONTROL_ID, "MSH-10",
            "An earlier message from this source has the same control ID but other content");

    private static final String SUPERSEDED =
            "A newer message for the same patient has been used already, so this one could undo newer data";

    private static final String PATIENT_SUPERSEDED =
            "A newer message has already written this patient's data, so what this one says about the patient is "
                    + "outdated";

    private static final String PATIENT_RETIRED = "A merge has retired the record number of this message, so what it "
            + "says about the patient is not used";

    /** The message that used a control ID first, compared with a later one. */
    private record Original(UUID id, boolean sameContent) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;
    /** Keeps a message and its attempts in step: both change, or neither does. */
    private final TransactionOperations transaction;
    private final RetiredPatients retired;
    private final PatientQueue queue;

    MessageStore(JdbcClient jdbc, JsonMapper json, TransactionOperations transaction) {
        this.jdbc = jdbc;
        this.json = json;
        this.transaction = transaction;
        this.retired = new RetiredPatients(jdbc);
        this.queue = new PatientQueue(jdbc, retired);
    }

    /**
     * Saves the payload byte for byte and claims it for the first attempt to process it. Once this
     * returns, the message survives a crash.
     */
    public Claim save(byte[] payload, Duration lease) {
        return save(payload, null, lease);
    }

    /**
     * Like {@link #save(byte[], Duration)}, with the sender that sent it.
     *
     * @param sentBy the name of the sender token that the message came with, or null if there was none
     */
    public Claim save(byte[] payload, String sentBy, Duration lease) {
        return transaction.execute(status -> startAttempt(jdbc.sql("""
                        insert into inbound_message (payload, sent_by, due_at)
                        values (:payload, :sentBy, now() + :lease * interval '1 millisecond')
                        returning id, received_at
                        """)
                .param("payload", payload)
                .param("sentBy", sentBy)
                .param("lease", lease.toMillis())
                .query((row, rowNumber) ->
                        new Claim(row.getObject("id", UUID.class), 1, 0, receivedAt(row), payload))
                .single()));
    }

    /**
     * Claims the message that has been due for the longest time, if there is one. Several callers may do
     * this at once: each of them gets another message. Skips messages that would have to wait for an
     * earlier one, which saves a pointless attempt. {@link #recordReading} is what enforces the order.
     */
    public Optional<Claim> claimDue(Duration lease) {
        return transaction.execute(status -> jdbc.sql("""
                        select id, attempt, attempts_before_restart, received_at, payload
                        from inbound_message message
                        where due_at <= now()
                          and not exists (select 1 from inbound_message other
                                          where %s
                                            and other.patient_order < message.patient_order
                                            and other.due_at is not null)
                        order by due_at
                        limit 1
                        for update of message skip locked
                        """.formatted(PatientQueue.SAME_PATIENT))
                .query((row, rowNumber) -> new Claim(
                        row.getObject("id", UUID.class), row.getInt("attempt") + 1,
                        row.getInt("attempts_before_restart"), receivedAt(row), row.getBytes("payload")))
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
     * @throws RestartRefusedException if it has not failed, if newer messages have written what it writes, or if
     *                                 another one that writes the same, or a merge, is not finished
     */
    public Optional<Claim> claimForRestart(UUID id, Duration lease) {
        return transaction.execute(status -> {
            queue.lock(id);
            Optional<InboundMessage> message = find(id);
            if (message.isEmpty()) {
                return Optional.empty();
            }
            if (message.get().status() != MessageStatus.FAILED) {
                throw new RestartRefusedException("Only a message with the status FAILED can be retried");
            }
            if (hasNothingLeftToWrite(message.get())) {
                throw new RestartRefusedException(SUPERSEDED);
            }
            refuseIfItWouldDisturbAnother(id);
            return restart(id, MessageStatus.FAILED, null, lease);
        });
    }

    /**
     * Claims a message that a supervisor has approved, so that one check is skipped in the attempt that this starts,
     * and in no other (ADR 23). Returns nothing if there is no such message. Joins the caller's transaction, if there
     * is one, so that the caller can record the approval with the claim.
     *
     * @param refusalOf   why the message cannot be approved, or nothing if it can. Asked again here, while the
     *                    patient's messages are locked, because the message may have changed since the caller looked
     * @param patientPart the part that the approval is about, one of the keys in {@link PatientWrites}. Refused if a
     *                    newer message has written it, because then what this one says about it is outdated
     * @param approvedBy  the user name of the supervisor, which the attempt keeps
     * @throws RestartRefusedException if it cannot be approved, or if it could undo a newer message
     */
    public Optional<Claim> claimForApproval(UUID id, Function<InboundMessage, Optional<String>> refusalOf,
            String patientPart, String approvedBy, Duration lease) {
        return transaction.execute(status -> {
            queue.lock(id);
            Optional<InboundMessage> message = find(id);
            if (message.isEmpty()) {
                return Optional.empty();
            }
            refusalOf.apply(message.get()).ifPresent(reason -> {
                throw new RestartRefusedException(reason);
            });
            Boolean isOvertaken = queue.overtakenParts(id).get(patientPart);
            if (isOvertaken == null) {
                // The message has the number that a merge has retired, and the part is that of the surviving one.
                throw new RestartRefusedException(PATIENT_RETIRED);
            }
            if (isOvertaken) {
                throw new RestartRefusedException(PATIENT_SUPERSEDED);
            }
            refuseIfItWouldDisturbAnother(id);
            return restart(id, message.get().status(), approvedBy, lease);
        });
    }

    private void refuseIfItWouldDisturbAnother(UUID id) {
        if (queue.wouldDisturbAnother(id)) {
            throw new RestartRefusedException("Another message that changes the same data of this patient is not "
                    + "finished yet. Try again when it is");
        }
    }

    /**
     * Lets the message have all its attempts once more, and starts the first of them.
     *
     * @param from       the status that the caller has seen. Nothing happens if it has changed since
     * @param approvedBy who approved this attempt, or null
     */
    private Optional<Claim> restart(UUID id, MessageStatus from, String approvedBy, Duration lease) {
        return jdbc.sql("""
                        update inbound_message
                        set status = 'RETRY_PENDING', attempts_before_restart = attempt, attempt = attempt + 1,
                            due_at = now() + :lease * interval '1 millisecond'
                        where id = :id and status = :from
                        returning attempt, attempts_before_restart, received_at, payload
                        """)
                .param("lease", lease.toMillis())
                .param("id", id)
                .param("from", from.name())
                .query((row, rowNumber) -> new Claim(id, row.getInt("attempt"),
                        row.getInt("attempts_before_restart"), receivedAt(row), row.getBytes("payload"),
                        approvedBy != null))
                .optional()
                .map(claim -> startAttempt(claim, approvedBy));
    }

    /**
     * Records what reading the message showed. The message becomes REJECTED if any issue is
     * an error. If its source has already used the control ID, it becomes DUPLICATE when the content
     * is the same, and REJECTED when it is not. It becomes WAITING if an earlier message for the same
     * patient is not finished. Otherwise, it can be written now, except for what newer messages have written.
     *
     * <p>A merge waits for the earlier messages of both its patients, and their later ones wait for it. If a merge has
     * retired the message's record number, the message belongs to the patient with the surviving one.
     *
     * <p>What may be written is decided here and for this attempt only. Until the attempt ends, later messages for
     * the patient wait, and older ones that write the same cannot be restarted. The next attempt decides again.
     *
     * @param type   null if the message does not say, or if CareBridge does not support it
     * @param writes null only if one of the issues is an error
     * @throws ClaimLostException if a newer attempt has replaced this one, as for every result
     */
    public Reading recordReading(Claim claim, MessageType type, String source, String controlId,
            PatientWrites writes, List<MessageIssue> issues) {
        try {
            return transaction.execute(status -> issues.stream().anyMatch(MessageIssue::isError)
                    ? finished(recordUnusable(claim, type, source, controlId, issues))
                    : recordUsable(claim, type, source, controlId, writes, issues));
        } catch (DuplicateKeyException e) {
            // PostgreSQL refuses further statements in a failed transaction, so this needs its own.
            return finished(transaction.execute(status -> recordRepeat(claim, type, source, controlId, issues)));
        }
    }

    private static Reading finished(InboundMessage message) {
        return new Reading(message, Set.of());
    }

    /**
     * Records that the message has been written to the FHIR server. If it is a merge, the record number that it
     * retires is replaced by the surviving one from now on, for every message that has it: those that are here, and
     * those that are still to come. Both happen, or neither does.
     *
     * <p>Whether two patients may be merged is up to the caller. If a merge names a number that is retired already, its
     * survivor is meant here, so that there is never a circle.
     */
    public InboundMessage recordSuccess(Claim claim, List<MessageIssue> issues) {
        return transaction.execute(status -> {
            boolean isMerge = queue.isMerge(claim.messageId());
            if (isMerge) {
                retired.lockAlone();
            }
            InboundMessage written = finish(claim, MessageStatus.SUCCEEDED, null, issues, Outcome.SUCCEEDED, null);
            if (isMerge) {
                queue.joinPatientsOf(claim.messageId());
            }
            return written;
        });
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
                        select number, started_at, finished_at, outcome, reason, birth_date_approved_by
                        from processing_attempt
                        where message_id = :id
                        order by number
                        """)
                .param("id", id)
                .query(MessageStore::toAttempt)
                .list();
    }

    private Claim startAttempt(Claim claim) {
        return startAttempt(claim, null);
    }

    /** @param birthDateApprovedBy the supervisor who approved this attempt, or null */
    private Claim startAttempt(Claim claim, String birthDateApprovedBy) {
        jdbc.sql("""
                        insert into processing_attempt (message_id, number, birth_date_approved_by)
                        values (:id, :attempt, :approvedBy)
                        """)
                .param("id", claim.messageId())
                .param("attempt", claim.attempt())
                .param("approvedBy", birthDateApprovedBy)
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
     * @param after where an earlier page ended, or null to start with the newest message
     */
    public MessagePage findPage(MessageFilter filter, MessageCursor after, int size) {
        var conditions = new ArrayList<String>();
        var parameters = new HashMap<String, Object>();
        if (!filter.statuses().isEmpty()) {
            conditions.add("status in (:statuses)");
            parameters.put("statuses", filter.statuses().stream().map(MessageStatus::name).toList());
        }
        if (filter.withWarnings()) {
            conditions.add("issues @> '[{\"severity\": \"WARNING\"}]'");
        }
        switch (filter.sender()) {
            case Sender.Anybody() -> {
            }
            case Sender.Source(String name) -> {
                conditions.add("source = :source");
                parameters.put("source", name);
            }
            // One that nobody has read yet has no source either, but it could still get one.
            case Sender.Unknown() -> conditions.add("source is null and due_at is null");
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
     * The patient as given to {@link #recordReading}, or the surviving one if a merge has retired that number.
     * Returns nothing if the message was rejected while it was read, if it repeats a control ID, or if it does not
     * exist. Patient data, so it must not reach a log.
     */
    public Optional<String> findPatientKey(UUID id) {
        return jdbc.sql("select patient_key from inbound_message where id = :id and patient_key is not null")
                .param("id", id).query(String.class).optional();
    }

    /**
     * The record number that is used instead of this one, or nothing if no merge has retired it. After several merges
     * it is the last one, which is never retired itself. While a merge can be written, the answers for its two numbers
     * do not change, because everything else about the two patients waits. Patient data, so it must not reach a log.
     */
    public Optional<String> findSurvivingKey(String patientKey) {
        return retired.findSurvivor(patientKey);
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
    private Reading recordUsable(Claim claim, MessageType type, String source, String controlId,
            PatientWrites writes, List<MessageIssue> issues) {
        PatientWrites current = queue.lock(writes);
        boolean firstReading = jdbc.sql("select patient_order is null from inbound_message where id = :id")
                .param("id", claim.messageId()).query(Boolean.class).single();
        TimeRange recordedAt = writes.recordedAt();
        InboundMessage read = change(claim, """
                        update inbound_message
                        set status = case status when 'WAITING' then 'RECEIVED' else status end,
                            type = :type, source = :source, control_id = :controlId,
                            issues = cast(:issues as jsonb), patient_key = :patientKey,
                            second_patient_key = :secondPatientKey, writes = :writes,
                            recorded_at = case when :isTimeKnown then tstzrange(
                                cast(:recordedFrom as timestamptz), cast(:recordedUntil as timestamptz)) end,
                            patient_order = coalesce(patient_order, nextval('inbound_message_patient_order'))
                        """)
                .param("type", nameOf(type))
                .param("source", source)
                .param("controlId", controlId)
                .param("patientKey", current.patientKey())
                .param("secondPatientKey", current.retiredKey())
                // As an array, which Spring passes on as it is. It would turn a list into several parameters.
                .param("writes", writes.keys().toArray(String[]::new))
                .param("isTimeKnown", recordedAt != null)
                .param("recordedFrom", recordedAt == null ? null : recordedAt.start().atOffset(ZoneOffset.UTC))
                .param("recordedUntil", recordedAt == null ? null : recordedAt.end().atOffset(ZoneOffset.UTC))
                .param("issues", json.writeValueAsString(issues))
                .query(this::toMessage)
                .optional()
                .orElseThrow(() -> new ClaimLostException(claim));
        // An earlier attempt ended before it knew the patient, so later messages could not wait for this one.
        if (firstReading && claim.attempt() > 1) {
            // One that is divisible waits for them instead, and then writes what they have left.
            if (!type.isDivisible() && queue.hasNewerArrival(claim.messageId())) {
                // Its place is before them, should somebody restart it. No two messages may have the same one, or
                // neither would wait for the other.
                change(claim, "update inbound_message set patient_order = -patient_order")
                        .query(this::toMessage).optional();
                return finished(recordFailure(claim, false, SUPERSEDED, Stream.concat(issues.stream(), Stream.of(
                        MessageIssue.error(MessageIssue.Code.SUPERSEDED, null, SUPERSEDED))).toList()));
            }
            queue.moveNewerArrivalsBehind(claim.messageId());
        }
        if (queue.hasEarlierUnfinished(claim.messageId())) {
            return finished(finish(claim, MessageStatus.WAITING, Duration.ZERO, issues, Outcome.POSTPONED, null));
        }
        return new Reading(read, type.isDivisible() ? overtakenPartsOf(claim.messageId()) : Set.of(),
                current.patientKey().equals(writes.patientKey()) ? null : current.patientKey());
    }

    private Set<String> overtakenPartsOf(UUID id) {
        return queue.overtakenParts(id).entrySet().stream()
                .filter(Map.Entry::getValue)
                .map(Map.Entry::getKey)
                .collect(Collectors.toSet());
    }

    /** Never true for a message that has not been read yet, because nobody knows what it writes. */
    private boolean hasNothingLeftToWrite(InboundMessage message) {
        Collection<Boolean> overtaken = queue.overtakenParts(message.id()).values();
        return overtaken.contains(true) && !(message.type().isDivisible() && overtaken.contains(false));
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
                row.getString("reason"),
                row.getString("birth_date_approved_by"));
    }

    private static Instant receivedAt(ResultSet row) throws SQLException {
        return row.getObject("received_at", OffsetDateTime.class).toInstant();
    }

    private static String nameOf(MessageType type) {
        return type == null ? null : type.name();
    }

    private InboundMessage toMessage(ResultSet row, int rowNumber) throws SQLException {
        String type = row.getString("type");
        return new InboundMessage(
                row.getObject("id", UUID.class),
                MessageStatus.valueOf(row.getString("status")),
                receivedAt(row),
                type == null ? null : MessageType.valueOf(type),
                row.getString("source"),
                row.getString("control_id"),
                row.getObject("duplicate_of", UUID.class),
                List.of(json.readValue(row.getString("issues"), MessageIssue[].class)),
                row.getString("sent_by"));
    }
}
