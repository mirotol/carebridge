package io.github.mirotol.carebridge.ingestion;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

import io.github.mirotol.carebridge.fhir.AdmissionWriter;
import io.github.mirotol.carebridge.fhir.FhirServerException;
import io.github.mirotol.carebridge.fhir.InvalidResourceException;
import io.github.mirotol.carebridge.fhir.LabResultsWriter;
import io.github.mirotol.carebridge.fhir.UcumUnits;
import io.github.mirotol.carebridge.fhir.UnknownPatientException;
import io.github.mirotol.carebridge.hl7.Admission;
import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.hl7.LabResults;
import io.github.mirotol.carebridge.hl7.MessageParser;
import io.github.mirotol.carebridge.hl7.MessageTypes;
import io.github.mirotol.carebridge.hl7.ParsedMessage;
import io.github.mirotol.carebridge.mapping.AdmissionMapper;
import io.github.mirotol.carebridge.mapping.LabResultsMapper;
import io.github.mirotol.carebridge.mapping.MappedAdmission;
import io.github.mirotol.carebridge.mapping.MappedLabResults;
import io.github.mirotol.carebridge.messaging.Claim;
import io.github.mirotol.carebridge.messaging.ClaimLostException;
import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageStatus;
import io.github.mirotol.carebridge.messaging.MessageStore;
import io.github.mirotol.carebridge.messaging.MessageType;

/**
 * Makes one attempt to take a message from its stored bytes to the FHIR server. The first attempt and
 * every later one are the same, so a message that failed needs nothing but its bytes to start again.
 */
@Service
class MessageProcessor {

    private static final Logger log = LoggerFactory.getLogger(MessageProcessor.class);

    private static final MessageIssue UNKNOWN_PATIENT = MessageIssue.error(
            MessageIssue.Code.UNKNOWN_PATIENT, "PID-3", "No patient on the FHIR server has this medical record number. "
                    + "Check the number, and retry this message once the patient's admission has arrived");

    private final MessageStore messages;
    private final MessageParser parser;
    private final AdmissionWriter admissionWriter;
    private final LabResultsWriter labResultsWriter;
    private final UcumUnits units;
    private final RetryProperties retry;

    MessageProcessor(
            MessageStore messages, MessageParser parser, AdmissionWriter admissionWriter,
            LabResultsWriter labResultsWriter, UcumUnits units, RetryProperties retry) {
        this.messages = messages;
        this.parser = parser;
        this.admissionWriter = admissionWriter;
        this.labResultsWriter = labResultsWriter;
        this.units = units;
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
        return switch (parsed.content()) {
            case null -> messages.recordReading(claim, MessageTypes.of(claim.payload()).orElse(null),
                    parsed.source(), parsed.controlId(), null, List.of(), parsed.issues());
            case Admission admission -> {
                MappedAdmission mapped = AdmissionMapper.map(admission);
                // There are no changes if the mapping found an error. The message is then recorded as rejected
                // and the writer never runs.
                yield recordAndWrite(claim, MessageType.ADMISSION, parsed, admission.medicalRecordNumber(),
                        List.of("admission"), mapped.issues(), () -> admissionWriter.write(mapped.changes()));
            }
            case LabResults results -> {
                MappedLabResults mapped = LabResultsMapper.map(results, units::isValid);
                List<String> orders = results.orders().stream()
                        .map(order -> "order " + key(order.fillerOrderNumber()))
                        .toList();
                yield recordAndWrite(claim, MessageType.LAB_RESULTS, parsed, results.medicalRecordNumber(), orders,
                        mapped.issues(), () -> labResultsWriter.write(mapped.changes()));
            }
        };
    }

    /** The system is a URI that we configured and has no "|", so two identifiers never give the same key. */
    private static String key(AssignedIdentifier identifier) {
        return identifier.system() + "|" + identifier.value();
    }

    /**
     * @param writes what the message writes, see {@link MessageStore#recordReading}. It starts with the kind,
     *               so that different kinds never share a key
     * @param writer returns what somebody should know. Nothing has been written if one of the issues is an error
     */
    private InboundMessage recordAndWrite(Claim claim, MessageType type, ParsedMessage parsed,
            AssignedIdentifier patient, List<String> writes, List<MessageIssue> issues,
            Supplier<List<MessageIssue>> writer) {
        InboundMessage read = messages.recordReading(
                claim, type, parsed.source(), parsed.controlId(), key(patient), writes, issues);
        boolean usable = read.status() == MessageStatus.RECEIVED || read.status() == MessageStatus.RETRY_PENDING;
        return usable ? write(claim, writer, read.issues()) : read;
    }

    private InboundMessage write(Claim claim, Supplier<List<MessageIssue>> writer, List<MessageIssue> warnings) {
        try {
            List<MessageIssue> issues = join(warnings, writer.get());
            return issues.stream().anyMatch(MessageIssue::isError)
                    ? messages.recordRejection(claim, issues)
                    : messages.recordSuccess(claim, issues);
        } catch (FhirServerException e) {
            return e.isTemporary() && claim.attemptSinceRestart() < retry.maxAttempts()
                    ? tryAgainLater(claim, warnings, e.getMessage())
                    : giveUp(claim, warnings, e.isTemporary(), e.getMessage());
        } catch (InvalidResourceException e) {
            // Somebody has to correct our mapping, or the resource that is already on the server.
            return giveUp(claim, warnings, false, e.getMessage());
        } catch (UnknownPatientException e) {
            // Trying again by ourselves would hold up the later messages for this patient, and the missing
            // admission may be one of them.
            log.warn("Message {} was not written in attempt {}: {}",
                    claim.messageId(), claim.attempt(), e.getMessage());
            return messages.recordFailure(claim, false, e.getMessage(), join(warnings, List.of(UNKNOWN_PATIENT)));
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
                nameOf(claim) + " could not be written to the FHIR server yet. CareBridge will try again"))));
    }

    private InboundMessage giveUp(Claim claim, List<MessageIssue> warnings, boolean temporary, String reason) {
        log.error("Message {} was not written in attempt {}, which was the last one: {}",
                claim.messageId(), claim.attempt(), reason);
        return messages.recordFailure(claim, temporary, reason, join(warnings, List.of(MessageIssue.error(
                MessageIssue.Code.NOT_WRITTEN, null,
                nameOf(claim) + " could not be written to the FHIR server"))));
    }

    /**
     * What to call the message in a text for the operator. Looks at the header only, because this is also
     * needed when reading the rest is what went wrong.
     */
    private static String nameOf(Claim claim) {
        return switch (MessageTypes.of(claim.payload()).orElse(null)) {
            case null -> "The message";
            case ADMISSION -> "The admission";
            case LAB_RESULTS -> "The lab results";
        };
    }

    private static List<MessageIssue> join(List<MessageIssue> warnings, List<MessageIssue> errors) {
        return Stream.concat(warnings.stream(), errors.stream()).toList();
    }
}
