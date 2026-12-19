package io.github.mirotol.carebridge.ingestion;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

import io.github.mirotol.carebridge.fhir.AdmissionWriter;
import io.github.mirotol.carebridge.fhir.FhirServerException;
import io.github.mirotol.carebridge.fhir.InvalidResourceException;
import io.github.mirotol.carebridge.hl7.AdmissionParser;
import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.hl7.ParsedMessage;
import io.github.mirotol.carebridge.mapping.AdmissionChanges;
import io.github.mirotol.carebridge.mapping.AdmissionMapper;
import io.github.mirotol.carebridge.mapping.MappedAdmission;
import io.github.mirotol.carebridge.messaging.Claim;
import io.github.mirotol.carebridge.messaging.ClaimLostException;
import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageStatus;
import io.github.mirotol.carebridge.messaging.MessageStore;

/**
 * Makes one attempt to take a message from its stored bytes to the FHIR server. The first attempt and
 * every later one are the same, so a message that failed needs nothing but its bytes to start again.
 */
@Service
class MessageProcessor {

    private static final Logger log = LoggerFactory.getLogger(MessageProcessor.class);

    private final MessageStore messages;
    private final AdmissionParser parser;
    private final AdmissionWriter writer;
    private final RetryProperties retry;

    MessageProcessor(MessageStore messages, AdmissionParser parser, AdmissionWriter writer, RetryProperties retry) {
        this.messages = messages;
        this.parser = parser;
        this.writer = writer;
        this.retry = retry;
    }

    /**
     * Returns the message as the attempt left it. Each step is saved before the next one starts, so
     * simultaneous copies of a message are told apart before anything is written to FHIR.
     */
    InboundMessage process(Claim claim) {
        try {
            if (claim.attemptSinceRestart() > retry.maxAttempts()) {
                // Only happens if attempts end without a result, for example because the message itself
                // makes CareBridge crash.
                return giveUp(claim, List.of(), false, "The last attempt was cut short");
            }
            return readAndWrite(claim);
        } catch (ClaimLostException e) {
            log.warn("{}", e.getMessage());
            return messages.find(claim.messageId()).orElseThrow();
        } catch (DataAccessException | TransactionException e) {
            // Our own database failed, so there is nowhere to record it. The message becomes due again.
            throw e;
        } catch (RuntimeException e) {
            // A mistake in CareBridge. The text of the exception is left out, because it can quote the message.
            log.error("Message {} caused {} at {}", claim.messageId(), e.getClass().getName(),
                    Stream.of(e.getStackTrace()).findFirst().orElse(null));
            return giveUp(claim, List.of(), false, "Unexpected " + e.getClass().getSimpleName() + " in CareBridge");
        }
    }

    private InboundMessage readAndWrite(Claim claim) {
        ParsedMessage parsed = parser.parse(claim.payload());
        if (parsed.admission() == null) {
            return messages.recordReading(claim, parsed.source(), parsed.controlId(), null, parsed.issues());
        }
        MappedAdmission mapped = AdmissionMapper.map(parsed.admission());
        AssignedIdentifier patient = mapped.changes().medicalRecordNumber();
        InboundMessage read = messages.recordReading(claim, parsed.source(), parsed.controlId(),
                patient.system() + "|" + patient.value(), mapped.issues());
        boolean usable = read.status() == MessageStatus.RECEIVED || read.status() == MessageStatus.RETRY_PENDING;
        return usable ? write(claim, mapped.changes(), read.issues()) : read;
    }

    private InboundMessage write(Claim claim, AdmissionChanges changes, List<MessageIssue> warnings) {
        try {
            List<MessageIssue> doubts = writer.write(changes);
            return doubts.isEmpty()
                    ? messages.recordSuccess(claim, warnings)
                    : messages.recordRejection(claim, join(warnings, doubts));
        } catch (FhirServerException e) {
            return e.isTemporary() && claim.attemptSinceRestart() < retry.maxAttempts()
                    ? tryAgainLater(claim, warnings, e.getMessage())
                    : giveUp(claim, warnings, e.isTemporary(), e.getMessage());
        } catch (InvalidResourceException e) {
            // Somebody has to correct our mapping, or the resource that is already on the server.
            return giveUp(claim, warnings, false, e.getMessage());
        }
    }

    private InboundMessage tryAgainLater(Claim claim, List<MessageIssue> warnings, String reason) {
        // Up to a fifth shorter or longer, so that messages that failed together do not all return together.
        double variation = ThreadLocalRandom.current().nextDouble(0.8, 1.2);
        Duration wait = Duration.ofMillis(
                (long) (retry.waitAfter(claim.attemptSinceRestart()).toMillis() * variation));
        log.warn("Message {} was not written in attempt {}, next one in {} s: {}",
                claim.messageId(), claim.attempt(), wait.toSeconds(), reason);
        return messages.recordRetry(claim, wait, reason, join(warnings, List.of(MessageIssue.error(
                MessageIssue.Code.NOT_WRITTEN, null,
                "The admission could not be written to the FHIR server yet. CareBridge will try again"))));
    }

    private InboundMessage giveUp(Claim claim, List<MessageIssue> warnings, boolean temporary, String reason) {
        log.error("Message {} was not written in attempt {}, which was the last one: {}",
                claim.messageId(), claim.attempt(), reason);
        return messages.recordFailure(claim, temporary, reason, join(warnings, List.of(MessageIssue.error(
                MessageIssue.Code.NOT_WRITTEN, null,
                "The admission could not be written to the FHIR server"))));
    }

    private static List<MessageIssue> join(List<MessageIssue> warnings, List<MessageIssue> errors) {
        return Stream.concat(warnings.stream(), errors.stream()).toList();
    }
}
