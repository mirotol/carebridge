package io.github.mirotol.carebridge.ingestion;

import java.util.List;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import io.github.mirotol.carebridge.hl7.Acknowledgment;
import io.github.mirotol.carebridge.hl7.Acknowledgment.Code;
import io.github.mirotol.carebridge.messaging.InboundMessage;
import io.github.mirotol.carebridge.messaging.MessageIssue;

/**
 * Passes a message on and turns the outcome into an acknowledgment. Does for MLLP what the status codes in
 * {@link Hl7HttpController} do for HTTP.
 */
@Component
class MllpAnswers {

    private static final Logger log = LoggerFactory.getLogger(MllpAnswers.class);

    /**
     * The header fields that the receiver has to check before anything else: type, processing ID, version and
     * acknowledgment mode. Any error in one of them refuses the message, also a missing value.
     */
    private static final Set<String> REFUSED_BY_HEADER = Set.of("MSH-9", "MSH-11", "MSH-12", "MSH-15");

    private static final MessageIssue EMPTY =
            MessageIssue.error(MessageIssue.Code.UNREADABLE, "MSH", "The message is empty");
    private static final MessageIssue TOO_LARGE = MessageIssue.error(MessageIssue.Code.UNSUPPORTED, null,
            "The message is larger than " + MessageIntake.MAX_MESSAGE_BYTES + " bytes, so it was not stored");
    private static final MessageIssue NOT_STORED = MessageIssue.error(MessageIssue.Code.NOT_WRITTEN, null,
            "CareBridge could not confirm that it has stored the message. Send it again later");

    private final MessageIntake intake;

    MllpAnswers(MessageIntake intake) {
        this.intake = intake;
    }

    /** Returns only when the message has been stored and the first attempt to process it is over. */
    byte[] answer(MllpReader.Frame frame) {
        byte[] payload = frame.content();
        if (frame.tooLarge()) {
            log.warn("Refused a message of more than {} bytes", MessageIntake.MAX_MESSAGE_BYTES);
            return Acknowledgment.of(payload, Code.AE, List.of(TOO_LARGE));
        }
        if (payload.length == 0) {
            return Acknowledgment.of(payload, Code.AE, List.of(EMPTY));
        }
        InboundMessage message;
        try {
            message = intake.receive(payload);
        } catch (RuntimeException e) {
            // Our own database, as in RetryWorker. If the message was stored after all, a repeat does no harm.
            // The text of the exception is left out, because it can quote a message.
            log.error("Could not confirm that a message was stored ({})", e.getClass().getSimpleName());
            return Acknowledgment.of(payload, Code.AR, List.of(NOT_STORED));
        }
        Code code = codeFor(message);
        // An accepted message can have an error that we are still working on. That is not the sender's concern.
        List<MessageIssue> issues = code == Code.AA
                ? message.issues().stream().filter(issue -> !issue.isError()).toList()
                : message.issues();
        return Acknowledgment.of(payload, code, issues);
    }

    private static Code codeFor(InboundMessage message) {
        return switch (message.status()) {
            // Stored, and from here on our responsibility. The sender need not send it again.
            case RECEIVED, WAITING, RETRY_PENDING, SUCCEEDED -> Code.AA;
            case REJECTED -> message.issues().stream().anyMatch(MllpAnswers::refusesTheHeader) ? Code.AR : Code.AE;
            case FAILED -> Code.AE;
            case DUPLICATE -> throw new IllegalStateException("A duplicate is answered with the first message");
        };
    }

    private static boolean refusesTheHeader(MessageIssue issue) {
        return issue.isError() && issue.location() != null && REFUSED_BY_HEADER.contains(issue.location());
    }
}
