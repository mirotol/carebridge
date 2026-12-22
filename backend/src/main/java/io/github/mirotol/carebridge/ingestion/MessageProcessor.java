package io.github.mirotol.carebridge.ingestion;

import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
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
import io.github.mirotol.carebridge.fhir.PatientMergeWriter;
import io.github.mirotol.carebridge.fhir.UcumUnits;
import io.github.mirotol.carebridge.fhir.UnknownPatientException;
import io.github.mirotol.carebridge.fhir.UnknownVisitException;
import io.github.mirotol.carebridge.hl7.Admission;
import io.github.mirotol.carebridge.hl7.AssignedIdentifier;
import io.github.mirotol.carebridge.hl7.FieldValue;
import io.github.mirotol.carebridge.hl7.LabResults;
import io.github.mirotol.carebridge.hl7.MessageParser;
import io.github.mirotol.carebridge.hl7.MessageTypes;
import io.github.mirotol.carebridge.hl7.ParsedMessage;
import io.github.mirotol.carebridge.hl7.PatientMerge;
import io.github.mirotol.carebridge.mapping.AdmissionChanges;
import io.github.mirotol.carebridge.mapping.AdmissionMapper;
import io.github.mirotol.carebridge.mapping.AdmissionPart;
import io.github.mirotol.carebridge.mapping.LabResultsMapper;
import io.github.mirotol.carebridge.mapping.MappedAdmission;
import io.github.mirotol.carebridge.mapping.MappedLabResults;
import io.github.mirotol.carebridge.mapping.MappedPatientMerge;
import io.github.mirotol.carebridge.mapping.PatientMergeChanges;
import io.github.mirotol.carebridge.mapping.PatientMergeMapper;
import io.github.mirotol.carebridge.messaging.Claim;
import io.github.mirotol.carebridge.messaging.ClaimLostException;
import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageIssue;
import io.github.mirotol.carebridge.messaging.MessageStatus;
import io.github.mirotol.carebridge.messaging.MessageStore;
import io.github.mirotol.carebridge.messaging.MessageType;
import io.github.mirotol.carebridge.messaging.PatientWrites;
import io.github.mirotol.carebridge.messaging.Reading;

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
    private static final MessageIssue MISSING_PATIENT = MessageIssue.error(
            MessageIssue.Code.UNKNOWN_PATIENT, "PID-3", "A newer message has already written this patient, but the "
                    + "FHIR server no longer has them. Retry this message once the patient is there again");
    private static final MessageIssue MISSING_VISIT = MessageIssue.error(
            MessageIssue.Code.UNKNOWN_VISIT, "PV1-19", "A newer message has already written this visit, but the "
                    + "FHIR server no longer has it. Retry this message once the visit is there again");
    private static final MessageIssue UNKNOWN_SURVIVOR = MessageIssue.error(
            MessageIssue.Code.UNKNOWN_PATIENT, "PID-3", "No patient on the FHIR server has the medical record number "
                    + "that should stay. Check the number, and retry this message once the patient's admission has "
                    + "arrived");
    private static final MessageIssue UNKNOWN_SURVIVOR_OF_RETIRED = MessageIssue.error(
            MessageIssue.Code.UNKNOWN_PATIENT, "PID-3", "A merge has replaced this medical record number by another "
                    + "one, which no patient on the FHIR server has. Retry this message once an admission with that "
                    + "number has arrived");
    private static final MessageIssue RETIRED_NUMBER = MessageIssue.warning(
            MessageIssue.Code.RETIRED_NUMBER, "PID-3", "A merge has retired this medical record number, so the message "
                    + "counts for the surviving patient. What it says about the patient's own data is not used");
    private static final MessageIssue PATIENT_SUPERSEDED = MessageIssue.warning(MessageIssue.Code.SUPERSEDED, "PID",
            "A newer message has already written this patient's data, so the data in this one was not used");
    private static final MessageIssue VISIT_SUPERSEDED = MessageIssue.warning(MessageIssue.Code.SUPERSEDED, "PV1",
            "A newer message has already written this visit, so the visit data in this one was not used");
    private static final MessageIssue END_SUPERSEDED = MessageIssue.warning(MessageIssue.Code.SUPERSEDED, "PV1-45",
            "A newer message has already said whether this visit has ended, so what this one says about that was "
                    + "not used");
    private static final MessageIssue CANCELLATION_SUPERSEDED = MessageIssue.warning(MessageIssue.Code.SUPERSEDED,
            "EVN", "A newer message has already said whether this visit takes place, so this one did not cancel it");

    private final MessageStore messages;
    private final MessageParser parser;
    private final AdmissionWriter admissionWriter;
    private final PatientMergeWriter patientMergeWriter;
    private final LabResultsWriter labResultsWriter;
    private final UcumUnits units;
    private final RetryProperties retry;

    MessageProcessor(
            MessageStore messages, MessageParser parser, AdmissionWriter admissionWriter,
            PatientMergeWriter patientMergeWriter, LabResultsWriter labResultsWriter, UcumUnits units,
            RetryProperties retry) {
        this.messages = messages;
        this.parser = parser;
        this.admissionWriter = admissionWriter;
        this.patientMergeWriter = patientMergeWriter;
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
                    parsed.source(), parsed.controlId(), null, parsed.issues()).message();
            case Admission admission -> {
                MappedAdmission mapped = AdmissionMapper.map(admission, claim.receivedAt());
                Map<AdmissionPart, String> keys = keysOf(admission);
                // There are no changes if the mapping found an error. The message is then recorded as rejected
                // and the writer never runs.
                yield recordAndWrite(claim, admission.type(), parsed,
                        new PatientWrites(key(admission.medicalRecordNumber()), List.copyOf(keys.values()),
                                mapped.recordedAt()),
                        mapped.issues(), reading -> writeAdmission(admission.type(), mapped.changes(), keys,
                                reading, claim.birthDateApproved()));
            }
            case PatientMerge merge -> {
                MappedPatientMerge mapped = PatientMergeMapper.map(merge, claim.receivedAt());
                String retired = key(merge.retiredNumber());
                yield recordAndWrite(claim, MessageType.PATIENT_MERGE, parsed,
                        new PatientWrites(key(merge.survivingNumber()), List.of("merge " + retired),
                                mapped.recordedAt(), retired),
                        mapped.issues(), reading -> writeMerge(mapped.changes(), reading));
            }
            case LabResults results -> {
                MappedLabResults mapped = LabResultsMapper.map(results, units::isValid);
                List<String> orders = results.orders().stream()
                        .map(order -> "order " + key(order.fillerOrderNumber()))
                        .toList();
                yield recordAndWrite(claim, MessageType.LAB_RESULTS, parsed,
                        // These messages do not say when they were recorded.
                        new PatientWrites(key(results.medicalRecordNumber()), orders, null),
                        mapped.issues(), reading -> labResultsWriter.write(reading.survivingKey() == null
                                ? mapped.changes()
                                : mapped.changes().withMedicalRecordNumber(identifier(reading.survivingKey()))));
            }
        };
    }

    /**
     * Whether a number is retired is up to our own records first. The FHIR server may not know, because it cannot
     * tell a patient whom it never had. If they say that this merge is done, the server is still asked: it may have got
     * the patient since.
     */
    private List<MessageIssue> writeMerge(PatientMergeChanges changes, Reading reading) {
        if (reading.survivingKey() != null) {
            return List.of(PatientMergeWriter.SURVIVOR_RETIRED);
        }
        boolean isMergedIntoAnother = messages.findSurvivingKey(key(changes.retiredNumber()))
                .filter(survivor -> !survivor.equals(key(changes.survivingNumber())))
                .isPresent();
        return isMergedIntoAnother
                ? List.of(PatientMergeWriter.MERGED_INTO_ANOTHER)
                : patientMergeWriter.write(changes);
    }

    /** @param birthDateApproved whether a supervisor has let this attempt replace a contradicting birth date */
    private List<MessageIssue> writeAdmission(MessageType type, AdmissionChanges changes,
            Map<AdmissionPart, String> keys, Reading reading, boolean birthDateApproved) {
        // The data of a retired record must never replace those of the surviving one, however new they are.
        boolean isRetired = reading.survivingKey() != null;
        var parts = EnumSet.noneOf(AdmissionPart.class);
        keys.forEach((part, key) -> {
            if (!reading.overtaken().contains(key) && !(isRetired && part == AdmissionPart.PATIENT)) {
                parts.add(part);
            }
        });
        var warnings = new ArrayList<MessageIssue>();
        for (AdmissionPart part : keys.keySet()) {
            // For a retired number, there is a warning already.
            if (!parts.contains(part) && !(isRetired && part == AdmissionPart.PATIENT)) {
                supersededIssue(type, part, parts).ifPresent(warnings::add);
            }
        }
        // Also if nothing is left to write, because the checks can still find something wrong.
        if (isRetired) {
            // An approval is for the patient's own data, which are not written here. So it counts for nothing.
            return join(warnings, admissionWriter.write(
                    changes.withMedicalRecordNumber(identifier(reading.survivingKey())), parts));
        }
        // Only an update can be approved. The type is checked before, and again here.
        return join(warnings, birthDateApproved && type == MessageType.PATIENT_UPDATE
                ? admissionWriter.writeWithApprovedBirthDate(changes, parts)
                : admissionWriter.write(changes, parts));
    }

    /** What the operator should know about a part that was left out, if anything was lost by it. */
    private static Optional<MessageIssue> supersededIssue(
            MessageType type, AdmissionPart leftOut, Set<AdmissionPart> parts) {
        return switch (leftOut) {
            case PATIENT -> Optional.of(PATIENT_SUPERSEDED);
            case VISIT -> Optional.of(VISIT_SUPERSEDED);
            // A cancelled visit has no end, whatever a newer message said about it.
            case END -> type == MessageType.ADMISSION_CANCELLED && parts.contains(AdmissionPart.TAKES_PLACE)
                    ? Optional.empty()
                    : Optional.of(END_SUPERSEDED);
            // Whoever wrote this has also written the visit, so an admission has its warning already.
            case TAKES_PLACE -> type == MessageType.ADMISSION_CANCELLED
                    ? Optional.of(CANCELLATION_SUPERSEDED)
                    : Optional.empty();
            case DISCHARGE -> Optional.empty();
        };
    }

    /**
     * The parts that a message has, each with the key that it is compared by. A message has only the parts that it says
     * something about, so that an update with an empty PV1-45, which says nothing about the end, cannot overtake a
     * discharge. In the order of {@link AdmissionPart}. Every key starts with its kind, so that different kinds never
     * share one.
     */
    private static Map<AdmissionPart, String> keysOf(Admission admission) {
        var keys = new EnumMap<AdmissionPart, String>(AdmissionPart.class);
        keys.put(AdmissionPart.PATIENT, patientPart(key(admission.medicalRecordNumber())));
        if (admission.visitNumber() == null) {
            return keys;
        }
        String visit = key(admission.visitNumber());
        MessageType type = admission.type();
        keys.put(AdmissionPart.VISIT, "visit " + visit);
        boolean saysEnd = switch (type) {
            case DISCHARGE, DISCHARGE_CANCELLED, ADMISSION_CANCELLED -> true;
            default -> !(admission.dischargedAt() instanceof FieldValue.Absent);
        };
        if (saysEnd) {
            keys.put(AdmissionPart.END, "end " + visit);
        }
        if (type == MessageType.ADMISSION || type == MessageType.ADMISSION_CANCELLED) {
            keys.put(AdmissionPart.TAKES_PLACE, "takes-place " + visit);
        }
        if (type == MessageType.DISCHARGE || type == MessageType.ADMISSION_CANCELLED) {
            keys.put(AdmissionPart.DISCHARGE, "discharge " + visit);
        }
        return keys;
    }

    /**
     * The key of the patient's own data. It has the record number in it, because after a merge two numbers are one
     * patient. What the hospital says about the retired record is then not newer data about the surviving one.
     */
    static String patientPart(String patientKey) {
        return "patient " + patientKey;
    }

    /** The system is a URI that we configured and has no "|", so two identifiers never give the same key. */
    private static String key(AssignedIdentifier identifier) {
        return identifier.system() + "|" + identifier.value();
    }

    /** The opposite of {@link #key}. */
    private static AssignedIdentifier identifier(String key) {
        int separator = key.indexOf('|');
        return new AssignedIdentifier(key.substring(0, separator), key.substring(separator + 1));
    }

    /**
     * @param writer learns what it must not write and whether the record number is retired, and returns what somebody
     *               should know. Nothing has been written if one of the issues is an error
     */
    private InboundMessage recordAndWrite(Claim claim, MessageType type, ParsedMessage parsed,
            PatientWrites writes, List<MessageIssue> issues, Function<Reading, List<MessageIssue>> writer) {
        Reading reading = messages.recordReading(claim, type, parsed.source(), parsed.controlId(), writes, issues);
        InboundMessage read = reading.message();
        boolean usable = read.status() == MessageStatus.RECEIVED || read.status() == MessageStatus.RETRY_PENDING;
        if (!usable) {
            return read;
        }
        boolean isRetired = reading.survivingKey() != null && type != MessageType.PATIENT_MERGE;
        MessageIssue unknownPatient = isRetired ? UNKNOWN_SURVIVOR_OF_RETIRED : switch (type) {
            case LAB_RESULTS -> UNKNOWN_PATIENT;
            case PATIENT_MERGE -> UNKNOWN_SURVIVOR;
            default -> MISSING_PATIENT;
        };
        return write(claim, () -> writer.apply(reading),
                isRetired ? join(read.issues(), List.of(RETIRED_NUMBER)) : read.issues(), unknownPatient);
    }

    /** @param unknownPatient what to tell the operator if the patient is not on the FHIR server */
    private InboundMessage write(Claim claim, Supplier<List<MessageIssue>> writer, List<MessageIssue> warnings,
            MessageIssue unknownPatient) {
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
        } catch (UnknownVisitException e) {
            log.warn("Message {} was not written in attempt {}: {}",
                    claim.messageId(), claim.attempt(), e.getMessage());
            return messages.recordFailure(claim, false, e.getMessage(), join(warnings, List.of(MISSING_VISIT)));
        } catch (UnknownPatientException e) {
            // Trying again by ourselves would hold up the later messages for this patient, and the missing
            // admission may be one of them.
            log.warn("Message {} was not written in attempt {}: {}",
                    claim.messageId(), claim.attempt(), e.getMessage());
            return messages.recordFailure(claim, false, e.getMessage(), join(warnings, List.of(unknownPatient)));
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
            case PATIENT_UPDATE -> "The patient update";
            case DISCHARGE -> "The discharge";
            case DISCHARGE_CANCELLED -> "The cancelled discharge";
            case ADMISSION_CANCELLED -> "The cancelled admission";
            case PATIENT_MERGE -> "The merge";
            case LAB_RESULTS -> "The lab results";
        };
    }

    private static List<MessageIssue> join(List<MessageIssue> warnings, List<MessageIssue> errors) {
        return Stream.concat(warnings.stream(), errors.stream()).toList();
    }
}
